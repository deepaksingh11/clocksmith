package com.clocksmith.execute;

import com.clocksmith.domain.JobRun;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * POSTs to {@code payload.url}. A non-2xx response fails the run. This is the
 * shape of a real webhook/cloud-scheduler target (EventBridge, Cloud
 * Scheduler) — and, not coincidentally, the shape the live-session Kafka
 * extension would generalize into "publish instead of POST".
 */
@Component
public class HttpJobHandler implements JobHandler {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public String type() {
        return "HTTP";
    }

    @Override
    public void execute(JobRun run, JsonNode payload) throws Exception {
        if (payload == null || !payload.hasNonNull("url")) {
            throw new IllegalArgumentException("HTTP handler requires a 'url' field in payload");
        }
        String url = payload.get("url").asText();
        long timeoutMs = payload.hasNonNull("timeoutMs") ? payload.get("timeoutMs").asLong() : 5000;
        String body = payload.hasNonNull("body") ? payload.get("body").toString() : "";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMs))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new RuntimeException("HTTP " + response.statusCode() + " from " + url);
        }
    }
}
