package com.clocksmith.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.Instant;

/**
 * Base for tests that need a real Postgres (Flyway runs against it automatically)
 * and a {@link MutableClock} instead of the wall clock.
 *
 * <p>The container is a deliberate "singleton container" (Testcontainers' own documented
 * pattern for this), started once from a static initializer rather than via {@code @Container}/
 * {@code @Testcontainers}: each concrete test class here gets its own Spring
 * {@code ApplicationContext} (their {@code @Import}s differ), so a per-class-managed container
 * would be stopped after the first class's tests and never restarted for the next. A plain
 * static field started once and never explicitly stopped survives across all of them; the
 * Ryuk sidecar Testcontainers starts alongside it still guarantees cleanup when the JVM exits.
 *
 * <p>Concrete subclasses must additionally declare {@code @Import(TestClockConfig.class)}
 * themselves: unlike {@code @SpringBootTest}, plain {@code @Import} isn't part of Spring's small
 * set of test-annotation-hierarchy-climbing annotations, so it has no effect declared only here.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class PostgresTestBase {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    // required = false: tests that exercise the real @Scheduled loop (SchedulerEndToEndTest)
    // don't import TestClockConfig and run against the real system clock instead.
    @Autowired(required = false)
    protected MutableClock clock;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM job_runs");
        jdbcTemplate.update("DELETE FROM jobs");
        if (clock != null) {
            clock.set(Instant.parse("2026-01-01T00:00:00Z"));
        }
    }
}
