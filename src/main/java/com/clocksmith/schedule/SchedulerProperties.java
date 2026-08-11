package com.clocksmith.schedule;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "clocksmith.scheduler")
public class SchedulerProperties {

    /** How often the claim loop ticks. */
    private long tickIntervalMs = 1000;

    /** Max due jobs claimed in a single tick — bounds work per tick under a large backlog. */
    private int claimBatchSize = 50;

    /** Hard cap on how many missed occurrences CATCH_UP will replay for one job in one tick. */
    private int catchUpMaxOccurrences = 100;

    public long getTickIntervalMs() {
        return tickIntervalMs;
    }

    public void setTickIntervalMs(long tickIntervalMs) {
        this.tickIntervalMs = tickIntervalMs;
    }

    public int getClaimBatchSize() {
        return claimBatchSize;
    }

    public void setClaimBatchSize(int claimBatchSize) {
        this.claimBatchSize = claimBatchSize;
    }

    public int getCatchUpMaxOccurrences() {
        return catchUpMaxOccurrences;
    }

    public void setCatchUpMaxOccurrences(int catchUpMaxOccurrences) {
        this.catchUpMaxOccurrences = catchUpMaxOccurrences;
    }
}
