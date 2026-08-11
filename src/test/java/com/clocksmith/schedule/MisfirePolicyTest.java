package com.clocksmith.schedule;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.MisfirePolicy;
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
 * Simulates the scheduler being "down": a job's stored {@code next_run_at} is left stale in the
 * past, then the clock is jumped forward past several would-have-fired occurrences, exactly as
 * would happen after a process restart following downtime.
 */
@Import(TestClockConfig.class)
class MisfirePolicyTest extends PostgresTestBase {

    @Autowired
    private SchedulerLoop scheduler;
    @Autowired
    private JobStore jobStore;
    @Autowired
    private JobRunStore runStore;
    @Autowired
    private SchedulerProperties props;
    @Autowired
    private ObjectMapper objectMapper;

    private Job createStaleJob(String name, MisfirePolicy policy, Instant staleDue) throws Exception {
        Instant now = clock.instant();
        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setName(name);
        job.setCronExpr("* * * * *");
        job.setTimezone(ZoneOffset.UTC);
        job.setHandlerType("SLEEP");
        job.setPayload(objectMapper.readTree("{\"ms\":1}"));
        job.setMisfirePolicy(policy);
        job.setEnabled(true);
        job.setNextRunAt(staleDue); // simulates "this was due while we were down"
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        return jobStore.insert(job);
    }

    @Test
    void skipFiresOnceAndJumpsPastTheBacklog() throws Exception {
        Instant staleDue = clock.instant();
        Job job = createStaleJob("skip-misfire", MisfirePolicy.SKIP, staleDue);
        clock.advance(Duration.ofMinutes(5)); // 5 missed occurrences while "down"

        scheduler.tick();

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var page = runStore.listRecent(50, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(1);
            assertThat(page.items().get(0).getScheduledFor()).isEqualTo(staleDue);
            assertThat(page.items().get(0).getStatus()).isEqualTo(RunStatus.SUCCEEDED);

            Job reloaded = jobStore.findActiveById(job.getId()).orElseThrow();
            assertThat(reloaded.getNextRunAt()).isAfter(clock.instant());
        });
    }

    @Test
    void catchUpReplaysEveryMissedOccurrence() throws Exception {
        Instant staleDue = clock.instant();
        Job job = createStaleJob("catchup-misfire", MisfirePolicy.CATCH_UP, staleDue);
        clock.advance(Duration.ofMinutes(5)); // due, due+1, ..., due+5 => 6 occurrences

        scheduler.tick();

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var page = runStore.listRecent(50, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(6);
            assertThat(page.items()).allSatisfy(run -> assertThat(run.getStatus()).isEqualTo(RunStatus.SUCCEEDED));
        });
    }

    @Test
    void catchUpCapsReplayAndDropsTheRest() throws Exception {
        Instant staleDue = clock.instant();
        Job job = createStaleJob("catchup-capped", MisfirePolicy.CATCH_UP, staleDue);
        int backlogMinutes = props.getCatchUpMaxOccurrences() + 50; // well past the cap
        clock.advance(Duration.ofMinutes(backlogMinutes));

        scheduler.tick();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var page = runStore.listRecent(props.getCatchUpMaxOccurrences() + 10, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(props.getCatchUpMaxOccurrences());

            Job reloaded = jobStore.findActiveById(job.getId()).orElseThrow();
            // dropped the remaining backlog entirely rather than continuing to replay it
            assertThat(reloaded.getNextRunAt()).isAfter(clock.instant());
        });
    }
}
