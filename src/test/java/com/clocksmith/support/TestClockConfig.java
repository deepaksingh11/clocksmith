package com.clocksmith.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class TestClockConfig {

    // Distinct bean name from ClockConfig's "clock" (avoids a same-name collision), and
    // @Primary so Clock-typed injection points resolve to this one unambiguously.
    @Bean
    @Primary
    public MutableClock mutableClock() {
        return MutableClock.at("2026-01-01T00:00:00Z");
    }
}
