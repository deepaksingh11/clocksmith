package com.clocksmith.api.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;

public record CreateJobRequest(
        @NotBlank String name,
        @NotBlank String cronExpr,
        String timezone,
        @NotBlank String handlerType,
        JsonNode payload,
        String misfirePolicy,
        Boolean enabled
) {
}
