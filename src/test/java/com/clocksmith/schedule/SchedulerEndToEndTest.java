package com.clocksmith.schedule;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.RunStatus;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.store.JobStore;
import com.clocksmith.support.PostgresTestBase;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The other scheduler tests drive {@link SchedulerLoop#tick()} directly against a fake clock —
 * fast and deterministic, but they'd stay green even if {@code @EnableScheduling} or the
 * {@code @Scheduled} annotation were deleted entirely, since nothing would ever call the real
 * loop on its own. This test runs against the real system clock and a fast tick interval,
 * touching nothing but the job it inserts, and waits for the scheduler to find and run it purely
 * through its own {@code @Scheduled} wiring — proving the loop is actually turned on in this
 * application, not just correct in isolation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "clocksmith.scheduler.tick-interval-ms=200")
class SchedulerEndToEndTest extends PostgresTestBase {

    @Autowired
    private JobStore jobStore;
    @Autowired
    private JobRunStore runStore;
    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void realSchedulerLoopPicksUpAndRunsADueJobOnItsOwn() {
        Instant now = Instant.now();
        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setName("e2e-" + UUID.randomUUID());
        job.setCronExpr("* * * * *");
        job.setTimezone(ZoneOffset.UTC);
        job.setHandlerType("SLEEP");
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("ms", 5);
        job.setPayload(payload);
        job.setMisfirePolicy(com.clocksmith.domain.MisfirePolicy.SKIP);
        job.setEnabled(true);
        job.setNextRunAt(now); // already due — no need to wait for a real cron minute to roll over
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        jobStore.insert(job);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var page = runStore.listRecent(5, null, job.getId(), null, null, null);
            assertThat(page.items()).hasSize(1);
            assertThat(page.items().get(0).getStatus()).isEqualTo(RunStatus.SUCCEEDED);
        });
    }
}
