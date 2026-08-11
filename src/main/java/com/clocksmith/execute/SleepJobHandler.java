package com.clocksmith.execute;

import com.clocksmith.domain.JobRun;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

/**
 * Sleeps for {@code payload.ms} milliseconds then succeeds. Exists to make
 * duration and overlap (a "slow job") demonstrable and testable without a
 * real dependency.
 */
@Component
public class SleepJobHandler implements JobHandler {

    @Override
    public String type() {
        return "SLEEP";
    }

    @Override
    public void execute(JobRun run, JsonNode payload) throws Exception {
        long ms = payload != null && payload.hasNonNull("ms") ? payload.get("ms").asLong() : 0;
        if (ms > 0) {
            Thread.sleep(ms);
        }
    }
}
