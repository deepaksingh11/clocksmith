package com.clocksmith.schedule;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CronEvaluatorTest {

    private static Instant next(String expr, String fromIso) {
        return CronEvaluator.next(expr, ZoneOffset.UTC, Instant.parse(fromIso));
    }

    @Test
    void everyMinute() {
        assertThat(next("* * * * *", "2026-01-01T10:00:00Z")).isEqualTo("2026-01-01T10:01:00Z");
    }

    @Test
    void singleValues() {
        assertThat(next("30 14 * * *", "2026-01-01T10:00:00Z")).isEqualTo("2026-01-01T14:30:00Z");
    }

    @Test
    void singleValueSameDayHasAlreadyPassedRollsToTomorrow() {
        assertThat(next("30 14 * * *", "2026-01-01T15:00:00Z")).isEqualTo("2026-01-02T14:30:00Z");
    }

    @Test
    void commaList() {
        assertThat(next("0 9,12,18 * * *", "2026-01-01T10:00:00Z")).isEqualTo("2026-01-01T12:00:00Z");
    }

    @Test
    void range() {
        assertThat(next("0 9-11 * * *", "2026-01-01T09:30:00Z")).isEqualTo("2026-01-01T10:00:00Z");
    }

    @Test
    void step() {
        assertThat(next("*/15 * * * *", "2026-01-01T10:01:00Z")).isEqualTo("2026-01-01T10:15:00Z");
    }

    @Test
    void rangeWithStep() {
        assertThat(next("10-40/10 * * * *", "2026-01-01T10:00:00Z")).isEqualTo("2026-01-01T10:10:00Z");
        assertThat(next("10-40/10 * * * *", "2026-01-01T10:10:00Z")).isEqualTo("2026-01-01T10:20:00Z");
    }

    @Test
    void monthField() {
        assertThat(next("0 0 1 3 *", "2026-01-15T00:00:00Z")).isEqualTo("2026-03-01T00:00:00Z");
    }

    @Test
    void leapYearFeb29() {
        assertThat(next("0 0 29 2 *", "2027-01-01T00:00:00Z")).isEqualTo("2028-02-29T00:00:00Z");
    }

    @Test
    void domAndDowBothRestrictedUseOrSemantics() {
        // 2026-01-05 is a Monday. "1st of month OR Monday" should match every Monday, plus the 1st.
        // 2026-01-01 is a Thursday and matches via day-of-month; 2026-01-05 (Mon) matches via day-of-week.
        assertThat(next("0 0 1 * 1", "2026-01-01T01:00:00Z")).isEqualTo("2026-01-05T00:00:00Z");
    }

    @Test
    void dowSevenMeansSundayJustLikeZero() {
        Instant viaZero = next("0 0 * * 0", "2026-01-01T00:00:00Z");
        Instant viaSeven = next("0 0 * * 7", "2026-01-01T00:00:00Z");
        assertThat(viaZero).isEqualTo(viaSeven);
    }

    @Test
    void noFutureOccurrenceThrows() {
        assertThatThrownBy(() -> next("0 0 30 2 *", "2026-01-01T00:00:00Z"))
                .isInstanceOf(NoFutureOccurrenceException.class);
    }

    @Test
    void rejectsWrongFieldCount() {
        assertThatThrownBy(() -> CronEvaluator.parse("* * * *"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("5 fields");
    }

    @Test
    void rejectsOutOfRangeValue() {
        assertThatThrownBy(() -> CronEvaluator.parse("60 * * * *"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("minute");
    }
}
