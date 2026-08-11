package com.clocksmith.api.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Partial update — a null field means "leave unchanged". There's therefore no
 * way to explicitly clear a field back to null via this API; not needed for
 * anything jobs currently have (payload defaults to {@code {}}, never null).
 */
public record UpdateJobRequest(
        String cronExpr,
        String timezone,
        JsonNode payload,
        String misfirePolicy,
        Boolean enabled
) {
}
