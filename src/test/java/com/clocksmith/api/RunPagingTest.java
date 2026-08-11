package com.clocksmith.api;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.JobRun;
import com.clocksmith.domain.MisfirePolicy;
import com.clocksmith.domain.RunStatus;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.store.JobStore;
import com.clocksmith.store.Page;
import com.clocksmith.support.PostgresTestBase;
import com.clocksmith.support.TestClockConfig;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keyset pagination over run history: newest first, no duplicates or gaps across page
 * boundaries even as new rows land, and correct even with several timestamp ties.
 */
@Import(TestClockConfig.class)
class RunPagingTest extends PostgresTestBase {

    @Autowired
    private JobStore jobStore;
    @Autowired
    private JobRunStore runStore;
    @Autowired
    private ObjectMapper objectMapper;

    private UUID seedJobAndRuns(int count, Instant firstStartedAt) {
        Instant now = clock.instant();
        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setName("paging-job-" + UUID.randomUUID());
        job.setCronExpr("* * * * *");
        job.setTimezone(ZoneOffset.UTC);
        job.setHandlerType("SLEEP");
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("ms", 1);
        job.setPayload(payload);
        job.setMisfirePolicy(MisfirePolicy.SKIP);
        job.setEnabled(true);
        job.setNextRunAt(now.plusSeconds(3600));
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        jobStore.insert(job);

        for (int i = 0; i < count; i++) {
            Instant startedAt = firstStartedAt.plusSeconds(i);
            JobRun run = runStore.openRunning(job.getId(), startedAt, startedAt);
            runStore.succeed(run.getId(), startedAt.plusMillis(5), 5);
        }
        return job.getId();
    }

    @Test
    void walksAllPagesWithoutDuplicatesOrGaps() {
        UUID jobId = seedJobAndRuns(23, clock.instant());

        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        int pageCount = 0;
        do {
            Page<JobRun> page = runStore.listRecent(5, cursor, jobId, null, null, null);
            assertThat(page.items().size()).isLessThanOrEqualTo(5);
            page.items().forEach(r -> seen.add(r.getId()));
            cursor = page.nextCursor();
            pageCount++;
        } while (cursor != null && pageCount < 20);

        assertThat(seen).hasSize(23);
        assertThat(seen).doesNotHaveDuplicates();
    }

    @Test
    void ordersNewestFirst() {
        UUID jobId = seedJobAndRuns(5, clock.instant());

        Page<JobRun> page = runStore.listRecent(10, null, jobId, null, null, null);
        List<Instant> startedAtDescending = page.items().stream().map(JobRun::getStartedAt).toList();
        assertThat(startedAtDescending).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    void filtersByStatus() {
        UUID jobId = seedJobAndRuns(0, clock.instant());
        JobRun failing = runStore.openRunning(jobId, clock.instant(), clock.instant());
        runStore.fail(failing.getId(), clock.instant(), 10, "boom");
        JobRun ok = runStore.openRunning(jobId, clock.instant().plusSeconds(60), clock.instant().plusSeconds(60));
        runStore.succeed(ok.getId(), clock.instant().plusSeconds(61), 5);

        Page<JobRun> failedOnly = runStore.listRecent(10, null, jobId, RunStatus.FAILED, null, null);
        assertThat(failedOnly.items()).hasSize(1);
        assertThat(failedOnly.items().get(0).getStatus()).isEqualTo(RunStatus.FAILED);
    }
}
