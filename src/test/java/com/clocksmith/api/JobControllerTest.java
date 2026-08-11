package com.clocksmith.api;

import com.clocksmith.api.dto.CreateJobRequest;
import com.clocksmith.api.dto.ErrorResponse;
import com.clocksmith.api.dto.JobResponse;
import com.clocksmith.api.dto.PageResponse;
import com.clocksmith.api.dto.UpdateJobRequest;
import com.clocksmith.store.JobRunStore;
import com.clocksmith.support.PostgresTestBase;
import com.clocksmith.support.TestClockConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestClockConfig.class)
class JobControllerTest extends PostgresTestBase {

    @LocalServerPort
    private int port;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JobRunStore runStore;
    @Autowired
    private ObjectMapper objectMapper;

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private CreateJobRequest sleepJob(String name) {
        return new CreateJobRequest(name, "* * * * *", null, "SLEEP",
                objectMapper.createObjectNode().put("ms", 5), null, null);
    }

    @Test
    void createsAndFetchesAJob() {
        ResponseEntity<JobResponse> created = rest.postForEntity(url("/jobs"), sleepJob("job-a"), JobResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JobResponse body = created.getBody();
        assertThat(body).isNotNull();
        assertThat(body.name()).isEqualTo("job-a");
        assertThat(body.handlerType()).isEqualTo("SLEEP");
        assertThat(body.timezone()).isEqualTo("UTC");
        assertThat(body.misfirePolicy()).isEqualTo("SKIP");
        assertThat(body.enabled()).isTrue();
        assertThat(body.nextRunAt()).isAfter(clock.instant());

        ResponseEntity<JobResponse> fetched = rest.getForEntity(url("/jobs/" + body.id()), JobResponse.class);
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody().id()).isEqualTo(body.id());
    }

    @Test
    void rejectsUnknownHandlerType() {
        CreateJobRequest req = new CreateJobRequest("bad-handler", "* * * * *", null, "CARRIER_PIGEON",
                null, null, null);
        ResponseEntity<ErrorResponse> resp = rest.postForEntity(url("/jobs"), req, ErrorResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().message()).contains("CARRIER_PIGEON");
    }

    @Test
    void rejectsInvalidCronExpression() {
        CreateJobRequest req = new CreateJobRequest("bad-cron", "not a cron", null, "SLEEP", null, null, null);
        ResponseEntity<ErrorResponse> resp = rest.postForEntity(url("/jobs"), req, ErrorResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void rejectsMissingRequiredFields() {
        CreateJobRequest req = new CreateJobRequest("", "", null, "", null, null, null);
        ResponseEntity<ErrorResponse> resp = rest.postForEntity(url("/jobs"), req, ErrorResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void rejectsDuplicateActiveName() {
        rest.postForEntity(url("/jobs"), sleepJob("dupe"), JobResponse.class);
        ResponseEntity<ErrorResponse> second = rest.postForEntity(url("/jobs"), sleepJob("dupe"), ErrorResponse.class);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void getMissingJobReturns404() {
        ResponseEntity<ErrorResponse> resp = rest.getForEntity(url("/jobs/" + UUID.randomUUID()), ErrorResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void patchUpdatesScheduleAndRecomputesNextRunAt() {
        JobResponse created = rest.postForEntity(url("/jobs"), sleepJob("patchable"), JobResponse.class).getBody();
        Instant originalNextRun = created.nextRunAt();

        UpdateJobRequest patch = new UpdateJobRequest("0 0 1 1 *", null, null, null, null);
        ResponseEntity<JobResponse> updated = rest.exchange(url("/jobs/" + created.id()),
                org.springframework.http.HttpMethod.PATCH,
                new org.springframework.http.HttpEntity<>(patch), JobResponse.class);

        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().cronExpr()).isEqualTo("0 0 1 1 *");
        assertThat(updated.getBody().nextRunAt()).isNotEqualTo(originalNextRun);
    }

    @Test
    void softDeleteHidesJobButKeepsItsRunHistory() {
        JobResponse created = rest.postForEntity(url("/jobs"), sleepJob("deletable"), JobResponse.class).getBody();
        runStore.openRunning(created.id(), created.nextRunAt(), clock.instant());

        ResponseEntity<Void> delete = rest.exchange(url("/jobs/" + created.id()),
                org.springframework.http.HttpMethod.DELETE, null, Void.class);
        assertThat(delete.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(rest.getForEntity(url("/jobs/" + created.id()), ErrorResponse.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        var page = runStore.listRecent(10, null, created.id(), null, null, null);
        assertThat(page.items()).hasSize(1); // history survives the delete
    }

    @Test
    void deletingUnknownJobReturns404() {
        ResponseEntity<Void> resp = rest.exchange(url("/jobs/" + UUID.randomUUID()),
                org.springframework.http.HttpMethod.DELETE, null, Void.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void listExcludesDeletedJobs() {
        JobResponse created = rest.postForEntity(url("/jobs"), sleepJob("list-me"), JobResponse.class).getBody();
        rest.exchange(url("/jobs/" + created.id()), org.springframework.http.HttpMethod.DELETE, null, Void.class);

        ResponseEntity<JobResponse[]> list = rest.getForEntity(url("/jobs"), JobResponse[].class);
        assertThat(list.getBody()).extracting(JobResponse::id).doesNotContain(created.id());
    }

    @SuppressWarnings("rawtypes")
    @Test
    void jobsRunsEndpointReturnsAPage() {
        JobResponse created = rest.postForEntity(url("/jobs"), sleepJob("has-runs"), JobResponse.class).getBody();
        runStore.openRunning(created.id(), created.nextRunAt(), clock.instant());

        ResponseEntity<PageResponse> page = rest.getForEntity(url("/jobs/" + created.id() + "/runs"), PageResponse.class);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody().items()).hasSize(1);
    }
}
