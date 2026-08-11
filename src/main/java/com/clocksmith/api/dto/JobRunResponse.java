package com.clocksmith.api.dto;

import com.clocksmith.domain.JobRun;

import java.time.Instant;
import java.util.UUID;

public record JobRunResponse(
        UUID id,
        UUID jobId,
        String status,
        Instant scheduledFor,
        Instant startedAt,
        Instant finishedAt,
        Long durationMs,
        String error
) {
    public static JobRunResponse from(JobRun run) {
        return new JobRunResponse(
                run.getId(), run.getJobId(), run.getStatus().name(), run.getScheduledFor(),
                run.getStartedAt(), run.getFinishedAt(), run.getDurationMs(), run.getError());
    }
}
