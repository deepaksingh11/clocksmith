package com.clocksmith.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One execution attempt of a {@link Job}. {@code scheduledFor} is the cron
 * occurrence this run represents; {@code startedAt} is when the scheduler
 * actually opened it. They diverge under a delayed tick or a CATCH_UP replay
 * — that gap is the whole point of tracking both.
 */
public class JobRun {

    private UUID id;
    private UUID jobId;
    private RunStatus status;
    private Instant scheduledFor;
    private Instant startedAt;
    private Instant finishedAt;
    private Long durationMs;
    private String error;

    public JobRun() {
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getJobId() {
        return jobId;
    }

    public void setJobId(UUID jobId) {
        this.jobId = jobId;
    }

    public RunStatus getStatus() {
        return status;
    }

    public void setStatus(RunStatus status) {
        this.status = status;
    }

    public Instant getScheduledFor() {
        return scheduledFor;
    }

    public void setScheduledFor(Instant scheduledFor) {
        this.scheduledFor = scheduledFor;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(Instant finishedAt) {
        this.finishedAt = finishedAt;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public void setDurationMs(Long durationMs) {
        this.durationMs = durationMs;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }
}
