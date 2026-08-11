package com.clocksmith.schedule;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * America/New_York in 2026: spring-forward is March 8 (2:00-2:59 AM doesn't exist),
 * fall-back is November 1 (1:00-1:59 AM happens twice). Policy under test:
 * a gap that swallows the whole target hour fires at the instant the clock jumps
 * forward to; an overlap fires on the first (earlier-offset) occurrence only.
 */
class DstTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");

    @Test
    void springForwardGapFiresWhenClockJumpsForward() {
        Instant from = ZonedDateTime.of(2026, 3, 8, 1, 0, 0, 0, NY).toInstant();

        Instant fired = CronEvaluator.next("30 2 * * *", NY, from);

        Instant expected = ZonedDateTime.of(2026, 3, 8, 3, 0, 0, 0, NY).toInstant();
        assertThat(fired).isEqualTo(expected);
        assertThat(fired.atZone(NY).getOffset()).isEqualTo(ZoneOffset.ofHours(-4)); // EDT
    }

    @Test
    void fallBackOverlapFiresOnlyOnce() {
        Instant beforeOverlap = ZonedDateTime.of(2026, 11, 1, 0, 0, 0, 0, NY).toInstant();

        Instant first = CronEvaluator.next("0 1 * * *", NY, beforeOverlap);
        Instant second = CronEvaluator.next("0 1 * * *", NY, first);

        // first fire is the earlier (EDT/-4) occurrence of the ambiguous 1 AM, not the later (EST/-5) one
        assertThat(first.atZone(NY).getOffset()).isEqualTo(ZoneOffset.ofHours(-4));
        assertThat(first).isEqualTo(ZonedDateTime.of(2026, 11, 1, 1, 0, 0, 0, NY).toInstant());

        // the very next occurrence is the FOLLOWING day, not the later-offset repeat of the same 1 AM
        assertThat(second).isEqualTo(ZonedDateTime.of(2026, 11, 2, 1, 0, 0, 0, NY).toInstant());
        assertThat(second.atZone(NY).getOffset()).isEqualTo(ZoneOffset.ofHours(-5)); // EST
    }
}
