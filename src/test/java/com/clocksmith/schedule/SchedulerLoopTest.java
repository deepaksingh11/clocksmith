package com.clocksmith.schedule;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.MisfirePolicy;
import com.clocksmith.domain.RunStatus;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.store.JobStore;
import com.clocksmith.support.PostgresTestBase;
import com.clocksmith.support.TestClockConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.assertj.core.api.Assertions.assertThat;

@Import(TestClockConfig.class)
class SchedulerLoopTest extends PostgresTestBase {

    @Autowired
    private SchedulerLoop scheduler;
    @Autowired
    private JobStore jobStore;
    @Autowired
    private JobRunStore runStore;
    @Autowired
    private ObjectMapper objectMapper;

    private Job createJob(String name, String cronExpr, String handlerType, String payloadJson, MisfirePolicy policy)
            throws Exception {
        Instant now = clock.instant();
        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setName(name);
        job.setCronExpr(cronExpr);
        job.setTimezone(ZoneOffset.UTC);
        job.setHandlerType(handlerType);
        job.setPayload(objectMapper.readTree(payloadJson));
        job.setMisfirePolicy(policy);
        job.setEnabled(true);
        job.setNextRunAt(CronEvaluator.next(cronExpr, ZoneOffset.UTC, now));
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        return jobStore.insert(job);
    }

    @Test
    void doesNotFireBeforeItsScheduledTime() throws Exception {
        createJob("not-due-yet", "* * * * *", "SLEEP", "{\"ms\":5}", MisfirePolicy.SKIP);
        scheduler.tick();

        // give any (incorrectly) dispatched virtual thread a moment, then assert nothing was recorded
        await().pollDelay(Duration.ofMillis(200)).atMost(Duration.ofSeconds(1)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM job_runs", Integer.class)).isZero());
    }

    @Test
    void firesAtScheduledTimeAndRecordsSuccessWithDuration() throws Exception {
        Job job = createJob("succeeds", "* * * * *", "SLEEP", "{\"ms\":20}", MisfirePolicy.SKIP);
        Instant scheduledFor = job.getNextRunAt();

        clock.set(scheduledFor);
        scheduler.tick();

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var page = runStore.listRecent(10, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(1);
            var run = page.items().get(0);
            assertThat(run.getStatus()).isEqualTo(RunStatus.SUCCEEDED);
            assertThat(run.getScheduledFor()).isEqualTo(scheduledFor);
            assertThat(run.getDurationMs()).isNotNull().isGreaterThanOrEqualTo(0);
            assertThat(run.getFinishedAt()).isNotNull();
        });
    }

    @Test
    void firesAtScheduledTimeAndRecordsFailureWithError() throws Exception {
        Job job = createJob("always-fails", "* * * * *", "FAIL", "{\"message\":\"boom\"}", MisfirePolicy.SKIP);
        clock.set(job.getNextRunAt());
        scheduler.tick();

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var page = runStore.listRecent(10, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(1);
            var run = page.items().get(0);
            assertThat(run.getStatus()).isEqualTo(RunStatus.FAILED);
            assertThat(run.getError()).isEqualTo("boom");
            assertThat(run.getDurationMs()).isNotNull();
        });
    }

    @Test
    void advancesNextRunAtPastTheFiredOccurrence() throws Exception {
        Job job = createJob("advances", "* * * * *", "SLEEP", "{\"ms\":1}", MisfirePolicy.SKIP);
        Instant firstDue = job.getNextRunAt();
        clock.set(firstDue);
        scheduler.tick();

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            Job reloaded = jobStore.findActiveById(job.getId()).orElseThrow();
            assertThat(reloaded.getNextRunAt()).isAfter(firstDue);
        });
    }
}
