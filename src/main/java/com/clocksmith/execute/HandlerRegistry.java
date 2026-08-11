package com.clocksmith.execute;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * All {@link JobHandler} beans, keyed by {@link JobHandler#type()}. Deliberately
 * has no {@code SHELL}/{@code EXEC} handler — see docs/adr/0003-no-shell-execution.md.
 */
@Component
public class HandlerRegistry {

    private final Map<String, JobHandler> handlers;

    public HandlerRegistry(List<JobHandler> handlers) {
        this.handlers = handlers.stream()
                .collect(Collectors.toUnmodifiableMap(JobHandler::type, Function.identity()));
    }

    public JobHandler get(String type) {
        JobHandler handler = handlers.get(type);
        if (handler == null) {
            throw new IllegalArgumentException("no handler registered for type '" + type + "'");
        }
        return handler;
    }

    public boolean supports(String type) {
        return handlers.containsKey(type);
    }

    public Set<String> supportedTypes() {
        return handlers.keySet();
    }
}
