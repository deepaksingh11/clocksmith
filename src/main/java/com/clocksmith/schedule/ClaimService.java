package com.clocksmith.schedule;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.MisfirePolicy;
import com.clocksmith.store.JobStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Claims due jobs and advances them past this occurrence, all inside one short
 * transaction so the {@code FOR UPDATE SKIP LOCKED} row locks are held for the
 * shortest possible window — job execution happens after this returns, outside
 * any transaction. Split into its own bean (rather than a method on
 * {@link SchedulerLoop}) because {@code @Transactional} only applies across a
 * Spring proxy boundary; a self-invoked method on the same bean would silently
 * run without a transaction.
 */
@Service
public class ClaimService {

    private final JobStore jobStore;
    private final SchedulerProperties props;

    public ClaimService(JobStore jobStore, SchedulerProperties props) {
        this.jobStore = jobStore;
        this.props = props;
    }

    public record ClaimedJob(Job job, List<Instant> occurrences) {
    }

    private record OccurrencePlan(List<Instant> occurrences, Instant nextRunAt) {
    }

    @Transactional
    public List<ClaimedJob> claimAndAdvance(Instant now) {
        List<Job> due = jobStore.claimDue(now, props.getClaimBatchSize());
        List<ClaimedJob> claimed = new ArrayList<>(due.size());
        for (Job job : due) {
            OccurrencePlan plan = planOccurrences(job, now);
            jobStore.bumpNextRunAt(job.getId(), plan.nextRunAt(), now);
            claimed.add(new ClaimedJob(job, plan.occurrences()));
        }
        return claimed;
    }

    /**
     * {@code job.getNextRunAt()} is the occurrence that made this job due — possibly stale if the
     * scheduler was down. SKIP fires that one occurrence and then jumps straight to whatever is next
     * after {@code now}, discarding any backlog in between. CATCH_UP replays every missed occurrence
     * from the stale value forward, capped, and only jumps past the backlog if the cap was hit.
     */
    private OccurrencePlan planOccurrences(Job job, Instant now) {
        CronEvaluator cron = CronEvaluator.parse(job.getCronExpr());
        ZoneId zone = job.getTimezone();
        Instant due = job.getNextRunAt();

        if (job.getMisfirePolicy() == MisfirePolicy.CATCH_UP) {
            List<Instant> occurrences = new ArrayList<>();
            Instant occurrence = due;
            int max = props.getCatchUpMaxOccurrences();
            while (!occurrence.isAfter(now) && occurrences.size() < max) {
                occurrences.add(occurrence);
                occurrence = cron.next(zone, occurrence);
            }
            Instant nextRunAt = occurrence.isAfter(now) ? occurrence : cron.next(zone, now);
            return new OccurrencePlan(occurrences, nextRunAt);
        }

        // SKIP: exactly the one due occurrence, then jump past any backlog.
        return new OccurrencePlan(List.of(due), cron.next(zone, now));
    }
}
