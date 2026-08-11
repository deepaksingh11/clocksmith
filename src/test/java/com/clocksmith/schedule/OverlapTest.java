package com.clocksmith.schedule;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.RunStatus;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.store.JobStore;
import com.clocksmith.support.PostgresTestBase;
import com.clocksmith.support.TestClockConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Rather than racing a real slow job against the 1s tick (slow and flaky), these tests put the
 * conflicting row in place directly: exactly the state a slow-running job or a losing claimer
 * would have left behind, deterministically and instantly.
 */
@Import(TestClockConfig.class)
class OverlapTest extends PostgresTestBase {

    @Autowired
    private SchedulerLoop scheduler;
    @Autowired
    private JobStore jobStore;
    @Autowired
    private JobRunStore runStore;
    @Autowired
    private ObjectMapper objectMapper;

    private Job createJob(String name) throws Exception {
        Instant now = clock.instant();
        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setName(name);
        job.setCronExpr("* * * * *");
        job.setTimezone(ZoneOffset.UTC);
        job.setHandlerType("SLEEP");
        job.setPayload(objectMapper.readTree("{\"ms\":1}"));
        job.setMisfirePolicy(com.clocksmith.domain.MisfirePolicy.SKIP);
        job.setEnabled(true);
        job.setNextRunAt(CronEvaluator.next(job.getCronExpr(), job.getTimezone(), now));
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        return jobStore.insert(job);
    }

    @Test
    void secondOccurrenceIsSkippedWhilePreviousRunIsStillActive() throws Exception {
        Job job = createJob("overlap-victim");
        Instant staleRunStart = clock.instant().minusSeconds(90);
        runStore.openRunning(job.getId(), staleRunStart.minusSeconds(60), staleRunStart); // still RUNNING

        clock.set(job.getNextRunAt());
        scheduler.tick();

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var page = runStore.listRecent(10, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(2);
            assertThat(page.items()).anySatisfy(run -> {
                assertThat(run.getStatus()).isEqualTo(RunStatus.SKIPPED);
                assertThat(run.getError()).contains("still active");
            });
            assertThat(page.items()).anySatisfy(run -> assertThat(run.getStatus()).isEqualTo(RunStatus.RUNNING));
        });
    }

    @Test
    void dedupePreventsDoubleRecordingTheSameOccurrence() throws Exception {
        Job job = createJob("dedupe-victim");
        Instant scheduledFor = job.getNextRunAt();
        // simulate another claimer having already opened (and finished) this exact occurrence
        var existing = runStore.openRunning(job.getId(), scheduledFor, clock.instant());
        runStore.succeed(existing.getId(), clock.instant(), 5);

        clock.set(scheduledFor);
        scheduler.tick();

        await().pollDelay(Duration.ofMillis(200)).atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            var page = runStore.listRecent(10, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(1); // no duplicate row was inserted
            assertThat(page.items().get(0).getStatus()).isEqualTo(RunStatus.SUCCEEDED);
        });
    }
}
