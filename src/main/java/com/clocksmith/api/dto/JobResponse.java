package com.clocksmith.api.dto;

import com.clocksmith.domain.Job;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

public record JobResponse(
        UUID id,
        String name,
        String cronExpr,
        String timezone,
        String handlerType,
        JsonNode payload,
        String misfirePolicy,
        boolean enabled,
        Instant nextRunAt,
        Instant createdAt,
        Instant updatedAt
) {
    public static JobResponse from(Job job) {
        return new JobResponse(
                job.getId(), job.getName(), job.getCronExpr(), job.getTimezone().getId(), job.getHandlerType(),
                job.getPayload(), job.getMisfirePolicy().name(), job.isEnabled(), job.getNextRunAt(),
                job.getCreatedAt(), job.getUpdatedAt());
    }
}
