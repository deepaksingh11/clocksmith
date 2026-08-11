package com.clocksmith.api;

import com.clocksmith.api.dto.JobRunResponse;
import com.clocksmith.api.dto.PageResponse;
import com.clocksmith.domain.JobRun;
import com.clocksmith.domain.RunStatus;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.store.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
public class RunController {

    private final JobRunStore runStore;

    public RunController(JobRunStore runStore) {
        this.runStore = runStore;
    }

    @GetMapping("/runs")
    public PageResponse<JobRunResponse> list(
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) UUID jobId,
            @RequestParam(required = false) RunStatus status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant since,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant until) {
        int cappedLimit = Math.min(Math.max(limit, 1), 500);
        Page<JobRun> page = runStore.listRecent(cappedLimit, cursor, jobId, status, since, until);
        List<JobRunResponse> items = page.items().stream().map(JobRunResponse::from).collect(Collectors.toList());
        return new PageResponse<>(items, page.nextCursor());
    }
}
