package com.clocksmith.schedule;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.support.CronExpression;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CronEvaluator} is hand-rolled precisely so it can be explained line by line — but "I wrote
 * it myself" isn't evidence it's correct. This cross-checks every combination of a representative
 * field-value set (day-of-week fixed to {@code *} throughout, to stay clear of the dom/dow OR-rule
 * edge which Spring and Unix cron implementations don't uniformly agree on) against Spring's own
 * {@link CronExpression}, across three anchor instants spread across the year.
 */
class CronDifferentialTest {

    private static final String[] MINUTES = {"*", "0", "30", "*/15", "0,15,30,45", "10-20"};
    private static final String[] HOURS = {"*", "0", "9", "9-17", "*/6", "0,12"};
    private static final String[] DOMS = {"*", "1", "15", "1-10", "*/10"};
    private static final String[] MONTHS = {"*", "1", "6", "3-9", "*/3"};
    private static final Instant[] FROM_INSTANTS = {
            Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2026-06-15T13:45:00Z"),
            Instant.parse("2026-12-31T23:59:00Z"),
    };

    @Test
    void matchesSpringCronExpressionAcrossFieldCombinations() {
        List<String> mismatches = new ArrayList<>();
        int compared = 0;

        for (String minute : MINUTES) {
            for (String hour : HOURS) {
                for (String dom : DOMS) {
                    for (String month : MONTHS) {
                        String expr = String.join(" ", minute, hour, dom, month, "*");
                        CronExpression spring = CronExpression.parse("0 " + expr);
                        for (Instant from : FROM_INSTANTS) {
                            compared++;
                            Instant mine = CronEvaluator.next(expr, ZoneOffset.UTC, from);
                            ZonedDateTime theirs = spring.next(from.atZone(ZoneOffset.UTC));
                            if (theirs == null || !mine.equals(theirs.toInstant())) {
                                mismatches.add(String.format(
                                        "expr='%s' from=%s -> mine=%s spring=%s",
                                        expr, from, mine, theirs == null ? "null" : theirs.toInstant()));
                            }
                        }
                    }
                }
            }
        }

        assertThat(compared).isGreaterThan(1000);
        assertThat(mismatches).isEmpty();
    }
}
