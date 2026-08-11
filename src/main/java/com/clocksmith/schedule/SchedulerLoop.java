package com.clocksmith.schedule;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.JobRun;
import com.clocksmith.execute.HandlerRegistry;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.store.RunConflictException;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * The tick: claim due jobs (see {@link ClaimService}), then dispatch each one onto its own
 * virtual thread. A job's occurrences run sequentially within its thread — that's what makes
 * a CATCH_UP replay of N missed occurrences behave as "run them one after another" rather than
 * "run N of them at once" — while different jobs still execute fully concurrently.
 */
@Component
public class SchedulerLoop {

    private static final Logger log = LoggerFactory.getLogger(SchedulerLoop.class);

    private final ClaimService claimService;
    private final JobRunStore runStore;
    private final HandlerRegistry registry;
    private final Clock clock;

    public SchedulerLoop(ClaimService claimService, JobRunStore runStore, HandlerRegistry registry, Clock clock) {
        this.claimService = claimService;
        this.runStore = runStore;
        this.registry = registry;
        this.clock = clock;
    }

    @PostConstruct
    void reapOnStartup() {
        int reaped = runStore.reapOrphanedRuns(clock.instant());
        if (reaped > 0) {
            log.warn("reaped {} run(s) left RUNNING by a previous process", reaped);
        }
    }

    @Scheduled(fixedDelayString = "${clocksmith.scheduler.tick-interval-ms:1000}")
    public void scheduledTick() {
        tick();
    }

    /** Public so tests can drive it directly against a controlled clock, without waiting on @Scheduled. */
    public void tick() {
        List<ClaimService.ClaimedJob> claimed = claimService.claimAndAdvance(clock.instant());
        for (ClaimService.ClaimedJob claimedJob : claimed) {
            Thread.ofVirtual()
                    .name("job-" + claimedJob.job().getName())
                    .start(() -> dispatch(claimedJob));
        }
    }

    private void dispatch(ClaimService.ClaimedJob claimedJob) {
        Job job = claimedJob.job();
        for (Instant scheduledFor : claimedJob.occurrences()) {
            runOne(job, scheduledFor);
        }
    }

    private void runOne(Job job, Instant scheduledFor) {
        JobRun run;
        try {
            run = runStore.openRunning(job.getId(), scheduledFor, clock.instant());
        } catch (RunConflictException e) {
            if (e.reason() == RunConflictException.Reason.ALREADY_RUNNING) {
                runStore.recordSkipped(job.getId(), scheduledFor, clock.instant(), "previous run still active");
                log.info("job {} skipped occurrence {}: previous run still active", job.getName(), scheduledFor);
            }
            // ALREADY_RECORDED: another claimer already opened this exact occurrence — nothing to do.
            return;
        }

        long t0 = clock.millis();
        try {
            registry.get(job.getHandlerType()).execute(run, job.getPayload());
            runStore.succeed(run.getId(), clock.instant(), clock.millis() - t0);
        } catch (Exception ex) {
            runStore.fail(run.getId(), clock.instant(), clock.millis() - t0, describe(ex));
            log.warn("job {} run {} failed: {}", job.getName(), run.getId(), describe(ex));
        }
    }

    private static String describe(Exception ex) {
        String message = ex.getMessage();
        return message != null ? message : ex.getClass().getSimpleName();
    }
}
