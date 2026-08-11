package com.clocksmith.execute;

import com.clocksmith.domain.JobRun;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

/**
 * Always throws. Exists purely so a failed run can be produced deterministically
 * in tests and demos, per the brief's "both a successful and a failed run must
 * be recorded and covered by tests" requirement.
 */
@Component
public class FailJobHandler implements JobHandler {

    @Override
    public String type() {
        return "FAIL";
    }

    @Override
    public void execute(JobRun run, JsonNode payload) throws Exception {
        String message = payload != null && payload.hasNonNull("message")
                ? payload.get("message").asText()
                : "job configured to always fail";
        throw new RuntimeException(message);
    }
}
