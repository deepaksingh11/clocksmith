package com.clocksmith.domain;

/**
 * What to do when the scheduler was down (or a tick was delayed) past one or
 * more occurrences of a job's cron schedule.
 */
public enum MisfirePolicy {
    /** Fire once for the earliest missed occurrence, then jump straight to the next future one. */
    SKIP,
    /** Replay every missed occurrence, oldest first, capped at {@code catch-up-max-occurrences}. */
    CATCH_UP
}
