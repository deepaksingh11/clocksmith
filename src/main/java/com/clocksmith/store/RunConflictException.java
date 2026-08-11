package com.clocksmith.store;

/** Thrown by {@link JobRunStore#openRunning} when opening a run would violate one of the two run invariants. */
public class RunConflictException extends RuntimeException {

    public enum Reason {
        /** {@code one_active_run_per_job} — this job already has a RUNNING row; the previous run hasn't finished. */
        ALREADY_RUNNING,
        /** {@code runs_dedupe} — a run for this exact (job, scheduledFor) occurrence already exists. */
        ALREADY_RECORDED
    }

    private final Reason reason;

    public RunConflictException(Reason reason, Throwable cause) {
        super(reason.name(), cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
