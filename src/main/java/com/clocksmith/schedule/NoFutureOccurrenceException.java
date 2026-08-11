package com.clocksmith.schedule;

/**
 * Thrown when a cron expression has no occurrence within the search horizon
 * (e.g. {@code 0 0 30 2 *} — February never has a 30th).
 */
public class NoFutureOccurrenceException extends RuntimeException {

    public NoFutureOccurrenceException(String cronExpr) {
        super("cron expression '" + cronExpr + "' has no future occurrence within the search horizon");
    }
}
