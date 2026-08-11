package com.clocksmith.api;

import com.clocksmith.api.dto.CreateJobRequest;
import com.clocksmith.api.dto.JobResponse;
import com.clocksmith.api.dto.JobRunResponse;
import com.clocksmith.api.dto.PageResponse;
import com.clocksmith.api.dto.UpdateJobRequest;
import com.clocksmith.domain.Job;
import com.clocksmith.domain.MisfirePolicy;
import com.clocksmith.domain.RunStatus;
import com.clocksmith.execute.HandlerRegistry;
import com.clocksmith.schedule.CronEvaluator;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.store.JobStore;
import com.clocksmith.store.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/jobs")
public class JobController {

    private final JobStore jobStore;
    private final JobRunStore runStore;
    private final HandlerRegistry registry;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public JobController(JobStore jobStore, JobRunStore runStore, HandlerRegistry registry, Clock clock,
                          ObjectMapper objectMapper) {
        this.jobStore = jobStore;
        this.runStore = runStore;
        this.registry = registry;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public JobResponse create(@Valid @RequestBody CreateJobRequest req) {
        ZoneId zone = ZoneId.of(req.timezone() == null ? "UTC" : req.timezone());
        String handlerType = requireSupportedHandler(req.handlerType());
        MisfirePolicy misfirePolicy = parseMisfirePolicy(req.misfirePolicy());
        Instant now = clock.instant();
        Instant firstRun = CronEvaluator.next(req.cronExpr(), zone, now);

        Job job = new Job();
        job.setId(UUID.randomUUID());
        job.setName(req.name());
        job.setCronExpr(req.cronExpr());
        job.setTimezone(zone);
        job.setHandlerType(handlerType);
        job.setPayload(req.payload() == null ? emptyObject() : req.payload());
        job.setMisfirePolicy(misfirePolicy);
        job.setEnabled(req.enabled() == null || req.enabled());
        job.setNextRunAt(firstRun);
        job.setCreatedAt(now);
        job.setUpdatedAt(now);

        return JobResponse.from(jobStore.insert(job));
    }

    @GetMapping
    public List<JobResponse> list() {
        return jobStore.findAllActive().stream().map(JobResponse::from).collect(Collectors.toList());
    }

    @GetMapping("/{id}")
    public JobResponse get(@PathVariable UUID id) {
        return JobResponse.from(requireJob(id));
    }

    @PatchMapping("/{id}")
    public JobResponse update(@PathVariable UUID id, @RequestBody UpdateJobRequest req) {
        Job job = requireJob(id);
        Instant now = clock.instant();
        boolean scheduleChanged = false;

        if (req.cronExpr() != null) {
            CronEvaluator.parse(req.cronExpr()); // validate before mutating
            job.setCronExpr(req.cronExpr());
            scheduleChanged = true;
        }
        if (req.timezone() != null) {
            job.setTimezone(ZoneId.of(req.timezone()));
            scheduleChanged = true;
        }
        if (req.payload() != null) {
            job.setPayload(req.payload());
        }
        if (req.misfirePolicy() != null) {
            job.setMisfirePolicy(parseMisfirePolicy(req.misfirePolicy()));
        }
        if (req.enabled() != null) {
            job.setEnabled(req.enabled());
            scheduleChanged = true; // re-enabling should reschedule from now, not from a stale past value
        }
        if (scheduleChanged && job.isEnabled()) {
            job.setNextRunAt(CronEvaluator.next(job.getCronExpr(), job.getTimezone(), now));
        }
        job.setUpdatedAt(now);

        jobStore.update(job);
        return JobResponse.from(job);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        if (!jobStore.softDelete(id, clock.instant())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "job not found: " + id);
        }
    }

    @GetMapping("/{id}/runs")
    public PageResponse<JobRunResponse> runsForJob(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) RunStatus status) {
        Page<com.clocksmith.domain.JobRun> page = runStore.listRecent(limit, cursor, id, status, null, null);
        return new PageResponse<>(page.items().stream().map(JobRunResponse::from).collect(Collectors.toList()),
                page.nextCursor());
    }

    private Job requireJob(UUID id) {
        return jobStore.findActiveById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "job not found: " + id));
    }

    private String requireSupportedHandler(String type) {
        if (!registry.supports(type)) {
            throw new IllegalArgumentException(
                    "unknown handlerType '" + type + "'; supported: " + registry.supportedTypes());
        }
        return type;
    }

    private MisfirePolicy parseMisfirePolicy(String raw) {
        if (raw == null) {
            return MisfirePolicy.SKIP;
        }
        try {
            return MisfirePolicy.valueOf(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown misfirePolicy '" + raw + "'; supported: SKIP, CATCH_UP");
        }
    }

    private ObjectNode emptyObject() {
        return objectMapper.createObjectNode();
    }
}
