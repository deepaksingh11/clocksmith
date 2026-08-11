package com.clocksmith.store;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque keyset-pagination cursor: {@code (startedAt, id)} of the last row
 * the caller saw, encoded so callers can't (usefully) construct one by hand
 * or assume it's an offset.
 */
public record RunCursor(Instant startedAt, UUID id) {

    public String encode() {
        String raw = startedAt.toEpochMilli() + ":" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static RunCursor decode(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int sep = raw.indexOf(':');
            Instant startedAt = Instant.ofEpochMilli(Long.parseLong(raw.substring(0, sep)));
            UUID id = UUID.fromString(raw.substring(sep + 1));
            return new RunCursor(startedAt, id);
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid cursor: '" + cursor + "'");
        }
    }
}
