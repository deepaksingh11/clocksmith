package com.clocksmith.execute;

import com.clocksmith.domain.JobRun;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Executes one job run. Implementations are stateless and registered by
 * {@link #type()}; adding a new one (e.g. a Kafka-publishing handler) never
 * touches the scheduler or the store.
 */
public interface JobHandler {

    /** The {@code handlerType} this implementation answers for, e.g. {@code "HTTP"}. */
    String type();

    /**
     * Runs the job. Throwing any exception marks the run FAILED with the
     * exception's message; returning normally marks it SUCCEEDED.
     */
    void execute(JobRun run, JsonNode payload) throws Exception;
}
