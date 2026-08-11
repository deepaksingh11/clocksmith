package com.clocksmith.store;

import com.clocksmith.domain.Job;
import com.clocksmith.domain.MisfirePolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.postgresql.util.PGobject;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JobStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public JobStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** @throws DuplicateKeyException if an active job with this name already exists */
    public Job insert(Job job) {
        jdbc.update("""
                INSERT INTO jobs (id, name, cron_expr, timezone, handler_type, payload,
                                   misfire_policy, enabled, next_run_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                job.getId(), job.getName(), job.getCronExpr(), job.getTimezone().getId(), job.getHandlerType(),
                toJsonb(job.getPayload()), job.getMisfirePolicy().name(), job.isEnabled(),
                Timestamp.from(job.getNextRunAt()), Timestamp.from(job.getCreatedAt()), Timestamp.from(job.getUpdatedAt()));
        return job;
    }

    public Optional<Job> findActiveById(UUID id) {
        List<Job> rows = jdbc.query(
                "SELECT * FROM jobs WHERE id = ? AND deleted_at IS NULL", this::mapRow, id);
        return rows.stream().findFirst();
    }

    public List<Job> findAllActive() {
        return jdbc.query("SELECT * FROM jobs WHERE deleted_at IS NULL ORDER BY created_at", this::mapRow);
    }

    /** Full-row update, used after mutating a {@link Job} loaded via {@link #findActiveById}. */
    public void update(Job job) {
        jdbc.update("""
                UPDATE jobs SET cron_expr = ?, timezone = ?, handler_type = ?, payload = ?,
                                misfire_policy = ?, enabled = ?, next_run_at = ?, updated_at = ?
                WHERE id = ? AND deleted_at IS NULL
                """,
                job.getCronExpr(), job.getTimezone().getId(), job.getHandlerType(), toJsonb(job.getPayload()),
                job.getMisfirePolicy().name(), job.isEnabled(), Timestamp.from(job.getNextRunAt()),
                Timestamp.from(job.getUpdatedAt()), job.getId());
    }

    /** @return true if a still-active job was found and soft-deleted */
    public boolean softDelete(UUID id, Instant now) {
        int updated = jdbc.update(
                "UPDATE jobs SET deleted_at = ?, updated_at = ? WHERE id = ? AND deleted_at IS NULL",
                Timestamp.from(now), Timestamp.from(now), id);
        return updated > 0;
    }

    /**
     * Claims up to {@code batchSize} due jobs with {@code SELECT ... FOR UPDATE SKIP LOCKED}: each
     * row is locked for the duration of the caller's transaction, and any other process racing to
     * claim the same row is skipped rather than blocked — the mechanism that lets a second scheduler
     * node run against the same table with zero coordination beyond Postgres itself.
     *
     * <p>Must be called inside a transaction; the caller is expected to advance {@code next_run_at}
     * (via {@link #bumpNextRunAt}) before that transaction commits, so the lock is held for the
     * shortest possible window — job execution itself happens after commit, outside this lock.
     */
    public List<Job> claimDue(Instant now, int batchSize) {
        return jdbc.query("""
                SELECT * FROM jobs
                WHERE enabled AND deleted_at IS NULL AND next_run_at <= ?
                ORDER BY next_run_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, this::mapRow, Timestamp.from(now), batchSize);
    }

    public void bumpNextRunAt(UUID id, Instant nextRunAt, Instant now) {
        jdbc.update("UPDATE jobs SET next_run_at = ?, updated_at = ? WHERE id = ?",
                Timestamp.from(nextRunAt), Timestamp.from(now), id);
    }

    private Job mapRow(ResultSet rs, int rowNum) throws SQLException {
        Job job = new Job();
        job.setId((UUID) rs.getObject("id"));
        job.setName(rs.getString("name"));
        job.setCronExpr(rs.getString("cron_expr"));
        job.setTimezone(ZoneId.of(rs.getString("timezone")));
        job.setHandlerType(rs.getString("handler_type"));
        job.setPayload(readJson(rs.getString("payload")));
        job.setMisfirePolicy(MisfirePolicy.valueOf(rs.getString("misfire_policy")));
        job.setEnabled(rs.getBoolean("enabled"));
        job.setNextRunAt(toInstant(rs.getTimestamp("next_run_at")));
        job.setDeletedAt(toInstant(rs.getTimestamp("deleted_at")));
        job.setCreatedAt(toInstant(rs.getTimestamp("created_at")));
        job.setUpdatedAt(toInstant(rs.getTimestamp("updated_at")));
        return job;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private JsonNode readJson(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception e) {
            throw new IllegalStateException("corrupt payload json in jobs table: " + raw, e);
        }
    }

    private PGobject toJsonb(JsonNode node) {
        try {
            PGobject pgObject = new PGobject();
            pgObject.setType("jsonb");
            pgObject.setValue(node == null ? "{}" : node.toString());
            return pgObject;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Convenience factory used by callers that only have a RowMapper<Job> need — exposed for tests. */
    public RowMapper<Job> rowMapper() {
        return this::mapRow;
    }
}
