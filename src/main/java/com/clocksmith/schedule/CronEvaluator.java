package com.clocksmith.schedule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.zone.ZoneOffsetTransition;
import java.util.Locale;

/**
 * Computes the next occurrence of a 5-field Unix-style cron expression
 * ({@code minute hour day-of-month month day-of-week}), without scanning
 * minute-by-minute: each field mismatch jumps straight to the next candidate
 * for the field above it (month -> day -> hour -> minute), so even a
 * once-a-year expression resolves in a handful of iterations.
 *
 * <p>Day-of-month and day-of-week follow standard cron OR semantics when
 * both are restricted (neither is {@code *}): a day matches if either field
 * matches. Day-of-week accepts 0-7, where both 0 and 7 mean Sunday.
 *
 * <p>DST: a spring-forward gap that swallows the target hour is resolved by
 * firing at the instant the clock jumps forward to (e.g. a "2:30 AM" job on
 * the night 2:00-2:59 doesn't exist fires at 3:00 AM instead). A fall-back
 * overlap (an hour that occurs twice) fires on the first occurrence only —
 * this falls out of {@link ZonedDateTime#of} picking the earlier offset by
 * default, plus the fact that our hour-stepping never revisits an hour it
 * has already advanced past within the same day. Gaps that swallow a single
 * minute rather than a whole target hour are not specially handled — real
 * IANA transitions land on hour boundaries, so this doesn't arise in
 * practice for the expressions this exercise cares about.
 */
public final class CronEvaluator {

    private static final int SEARCH_HORIZON_YEARS = 4;

    private final String source;
    private final boolean[] minutes; // index 0-59
    private final boolean[] hours;   // index 0-23
    private final boolean[] doms;    // index 1-31
    private final boolean[] months;  // index 1-12
    private final boolean[] dows;    // index 0-6 (Sunday=0)
    private final boolean domIsStar;
    private final boolean dowIsStar;

    private CronEvaluator(String source, boolean[] minutes, boolean[] hours, boolean[] doms,
                           boolean[] months, boolean[] dows, boolean domIsStar, boolean dowIsStar) {
        this.source = source;
        this.minutes = minutes;
        this.hours = hours;
        this.doms = doms;
        this.months = months;
        this.dows = dows;
        this.domIsStar = domIsStar;
        this.dowIsStar = dowIsStar;
    }

    /** Parses a 5-field cron expression, throwing {@link IllegalArgumentException} if it's invalid. */
    public static CronEvaluator parse(String expr) {
        if (expr == null) {
            throw new IllegalArgumentException("cron expression must not be null");
        }
        String[] fields = expr.trim().split("\\s+");
        if (fields.length != 5) {
            throw new IllegalArgumentException(
                    "cron expression must have 5 fields (minute hour day-of-month month day-of-week), got: '" + expr + "'");
        }
        boolean[] minutes = parseField(fields[0], "minute", 0, 59);
        boolean[] hours = parseField(fields[1], "hour", 0, 23);
        boolean[] doms = parseField(fields[2], "day-of-month", 1, 31);
        boolean[] months = parseField(fields[3], "month", 1, 12);
        boolean[] dowRaw = parseField(fields[4], "day-of-week", 0, 7);
        boolean[] dows = new boolean[7];
        System.arraycopy(dowRaw, 0, dows, 0, 7);
        dows[0] = dows[0] || dowRaw[7]; // 7 also means Sunday
        return new CronEvaluator(expr, minutes, hours, doms, months, dows,
                fields[2].trim().equals("*"), fields[4].trim().equals("*"));
    }

    /** Convenience one-shot: parse {@code cronExpr} and compute the next occurrence after {@code from}. */
    public static Instant next(String cronExpr, ZoneId zone, Instant from) {
        return parse(cronExpr).next(zone, from);
    }

    /**
     * The next occurrence strictly after {@code from}, evaluated in {@code zone}.
     *
     * @throws NoFutureOccurrenceException if none exists within {@link #SEARCH_HORIZON_YEARS} years
     */
    public Instant next(ZoneId zone, Instant from) {
        ZonedDateTime t = from.atZone(zone).withSecond(0).withNano(0).plusMinutes(1);
        ZonedDateTime limit = t.plusYears(SEARCH_HORIZON_YEARS);

        while (t.isBefore(limit)) {
            if (!months[t.getMonthValue()]) {
                t = startOfNextMonth(t);
                continue;
            }
            if (!dayMatches(t)) {
                t = startOfNextDay(t);
                continue;
            }
            HourStep step = stepToNextMatchingHour(t);
            if (step.satisfiesOccurrence()) {
                return step.time().toInstant();
            }
            if (!step.time().equals(t)) {
                t = step.time();
                continue;
            }
            if (!minutes[t.getMinute()]) {
                // Local-clock advance, not instant advance: plusMinutes() on a ZonedDateTime adds to
                // the instant time-line, which during a fall-back overlap would walk straight through
                // the repeated hour a second time (since 60 real seconds later can still read as the
                // same-or-earlier wall-clock minute). Stepping the local date-time and re-resolving
                // guarantees each local minute-of-day is visited at most once.
                t = ZonedDateTime.of(t.toLocalDateTime().plusMinutes(1), t.getZone());
                continue;
            }
            return t.toInstant();
        }
        throw new NoFutureOccurrenceException(source);
    }

    private boolean dayMatches(ZonedDateTime t) {
        boolean domOk = doms[t.getDayOfMonth()];
        boolean dowOk = dows[t.getDayOfWeek().getValue() % 7];
        if (!domIsStar && !dowIsStar) {
            return domOk || dowOk; // standard cron: both restricted -> OR
        }
        return domOk && dowOk;
    }

    /** Either the current hour already matches, or the position (and whether it directly is the answer) after advancing. */
    private record HourStep(ZonedDateTime time, boolean satisfiesOccurrence) {
    }

    private HourStep stepToNextMatchingHour(ZonedDateTime t) {
        if (hours[t.getHour()]) {
            return new HourStep(t, false);
        }
        ZoneId zone = t.getZone();
        LocalDateTime candidate = t.toLocalDateTime().withMinute(0).withSecond(0).withNano(0).plusHours(1);
        ZoneOffsetTransition transition = zone.getRules().getTransition(candidate);
        if (transition != null && transition.isGap() && hours[candidate.getHour()]) {
            // the target hour never occurs locally on this day (spring-forward) —
            // fire at the instant the clock jumps forward past it.
            return new HourStep(transition.getDateTimeAfter().atZone(zone), true);
        }
        return new HourStep(ZonedDateTime.of(candidate, zone), false);
    }

    private ZonedDateTime startOfNextHour(ZonedDateTime t) {
        LocalDateTime ldt = t.toLocalDateTime().withMinute(0).withSecond(0).withNano(0).plusHours(1);
        return ZonedDateTime.of(ldt, t.getZone());
    }

    private ZonedDateTime startOfNextDay(ZonedDateTime t) {
        LocalDate nextDate = t.toLocalDate().plusDays(1);
        return ZonedDateTime.of(nextDate, LocalTime.MIDNIGHT, t.getZone());
    }

    private ZonedDateTime startOfNextMonth(ZonedDateTime t) {
        int year = t.getYear();
        int month = t.getMonthValue();
        if (month == 12) {
            year++;
            month = 1;
        } else {
            month++;
        }
        return ZonedDateTime.of(LocalDate.of(year, month, 1), LocalTime.MIDNIGHT, t.getZone());
    }

    private static boolean[] parseField(String rawField, String fieldName, int min, int max) {
        boolean[] allowed = new boolean[max + 1];
        for (String part : rawField.trim().split(",")) {
            String rangePart = part;
            int step = 1;
            int slash = part.indexOf('/');
            if (slash >= 0) {
                rangePart = part.substring(0, slash);
                step = parseInt(part.substring(slash + 1), fieldName, rawField);
            }
            int start;
            int end;
            if (rangePart.equals("*")) {
                start = min;
                end = max;
            } else {
                int dash = rangePart.indexOf('-');
                if (dash > 0) {
                    start = parseInt(rangePart.substring(0, dash), fieldName, rawField);
                    end = parseInt(rangePart.substring(dash + 1), fieldName, rawField);
                } else {
                    start = end = parseInt(rangePart, fieldName, rawField);
                }
            }
            if (start < min || end > max || start > end || step < 1) {
                throw new IllegalArgumentException(String.format(Locale.ROOT,
                        "invalid %s field '%s': values must be within %d-%d", fieldName, rawField, min, max));
            }
            for (int v = start; v <= end; v += step) {
                allowed[v] = true;
            }
        }
        return allowed;
    }

    private static int parseInt(String s, String fieldName, String rawField) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "invalid " + fieldName + " field '" + rawField + "': not a number: '" + s + "'");
        }
    }

    public String source() {
        return source;
    }
}
