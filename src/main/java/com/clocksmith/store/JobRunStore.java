package com.clocksmith.store;

import com.clocksmith.domain.JobRun;
import com.clocksmith.domain.RunStatus;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Repository
public class JobRunStore {

    private final JdbcTemplate jdbc;

    public JobRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Opens a RUNNING row for this occurrence.
     *
     * @throws RunConflictException ALREADY_RUNNING if the job already has an active run
     *         (overlap), or ALREADY_RECORDED if this exact occurrence was already opened
     *         by someone else (race between two claimers, or a CATCH_UP replay retried).
     */
    public JobRun openRunning(UUID jobId, Instant scheduledFor, Instant startedAt) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.update("""
                    INSERT INTO job_runs (id, job_id, status, scheduled_for, started_at)
                    VALUES (?, ?, 'RUNNING', ?, ?)
                    """, id, jobId, Timestamp.from(scheduledFor), Timestamp.from(startedAt));
        } catch (DataIntegrityViolationException e) {
            throw new RunConflictException(classify(e), e);
        }
        JobRun run = new JobRun();
        run.setId(id);
        run.setJobId(jobId);
        run.setStatus(RunStatus.RUNNING);
        run.setScheduledFor(scheduledFor);
        run.setStartedAt(startedAt);
        return run;
    }

    public void succeed(UUID runId, Instant finishedAt, long durationMs) {
        jdbc.update("UPDATE job_runs SET status = 'SUCCEEDED', finished_at = ?, duration_ms = ? WHERE id = ?",
                Timestamp.from(finishedAt), durationMs, runId);
    }

    public void fail(UUID runId, Instant finishedAt, long durationMs, String error) {
        jdbc.update("UPDATE job_runs SET status = 'FAILED', finished_at = ?, duration_ms = ?, error = ? WHERE id = ?",
                Timestamp.from(finishedAt), durationMs, truncate(error), runId);
    }

    /** Records a skipped occurrence (overlap, or a race lost to another claimer) without ever running it. */
    public void recordSkipped(UUID jobId, Instant scheduledFor, Instant now, String reason) {
        try {
            jdbc.update("""
                    INSERT INTO job_runs (id, job_id, status, scheduled_for, started_at, finished_at, duration_ms, error)
                    VALUES (?, ?, 'SKIPPED', ?, ?, ?, 0, ?)
                    """, UUID.randomUUID(), jobId, Timestamp.from(scheduledFor), Timestamp.from(now), Timestamp.from(now), reason);
        } catch (DataIntegrityViolationException e) {
            // someone else already recorded this occurrence (SUCCEEDED/FAILED/SKIPPED) — fine, nothing to do.
        }
    }

    /** On startup: any row still RUNNING belongs to a process that died mid-run. Fail it honestly. */
    public int reapOrphanedRuns(Instant now) {
        return jdbc.update("""
                UPDATE job_runs
                SET status = 'FAILED',
                    finished_at = ?,
                    duration_ms = (EXTRACT(EPOCH FROM (?::timestamptz - started_at)) * 1000)::bigint,
                    error = 'orphaned by restart'
                WHERE status = 'RUNNING'
                """, Timestamp.from(now), Timestamp.from(now));
    }

    /** Newest-first, optionally filtered, keyset-paginated across all jobs. */
    public Page<JobRun> listRecent(int limit, String cursor, UUID jobId, RunStatus status, Instant since, Instant until) {
        StringBuilder sql = new StringBuilder("SELECT * FROM job_runs WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (jobId != null) {
            sql.append(" AND job_id = ?");
            params.add(jobId);
        }
        if (status != null) {
            sql.append(" AND status = ?");
            params.add(status.name());
        }
        if (since != null) {
            sql.append(" AND started_at >= ?");
            params.add(Timestamp.from(since));
        }
        if (until != null) {
            sql.append(" AND started_at <= ?");
            params.add(Timestamp.from(until));
        }
        if (cursor != null) {
            RunCursor decoded = RunCursor.decode(cursor);
            sql.append(" AND (started_at, id) < (?, ?)");
            params.add(Timestamp.from(decoded.startedAt()));
            params.add(decoded.id());
        }
        sql.append(" ORDER BY started_at DESC, id DESC LIMIT ?");
        params.add(limit + 1); // fetch one extra to know whether there's a next page

        List<JobRun> rows = jdbc.query(sql.toString(), this::mapRow, params.toArray());
        boolean hasMore = rows.size() > limit;
        List<JobRun> page = hasMore ? rows.subList(0, limit) : rows;
        String nextCursor = hasMore
                ? new RunCursor(page.get(page.size() - 1).getStartedAt(), page.get(page.size() - 1).getId()).encode()
                : null;
        return new Page<>(page, nextCursor);
    }

    private RunConflictException.Reason classify(DataIntegrityViolationException e) {
        Throwable cause = e.getRootCause();
        if (cause instanceof PSQLException psql && psql.getServerErrorMessage() != null) {
            String constraint = psql.getServerErrorMessage().getConstraint();
            if ("one_active_run_per_job".equals(constraint)) {
                return RunConflictException.Reason.ALREADY_RUNNING;
            }
            if ("runs_dedupe".equals(constraint)) {
                return RunConflictException.Reason.ALREADY_RECORDED;
            }
        }
        // unrecognized constraint — safest to treat as "someone else already has this" rather than crash the tick
        return RunConflictException.Reason.ALREADY_RECORDED;
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }

    private JobRun mapRow(ResultSet rs, int rowNum) throws SQLException {
        JobRun run = new JobRun();
        run.setId((UUID) rs.getObject("id"));
        run.setJobId((UUID) rs.getObject("job_id"));
        run.setStatus(RunStatus.valueOf(rs.getString("status")));
        run.setScheduledFor(toInstant(rs.getTimestamp("scheduled_for")));
        run.setStartedAt(toInstant(rs.getTimestamp("started_at")));
        run.setFinishedAt(toInstant(rs.getTimestamp("finished_at")));
        Object durationMs = rs.getObject("duration_ms");
        run.setDurationMs(durationMs == null ? null : ((Number) durationMs).longValue());
        run.setError(rs.getString("error"));
        return run;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
