package com.clocksmith;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * The single seam that makes time-dependent behavior testable: every
 * {@code src/main} class that needs "now" takes this bean instead of calling
 * {@code Instant.now()} directly. Tests {@code @Import} a {@code @Primary} clock
 * config that registers a mutable fake and drive the scheduler deterministically
 * instead of sleeping — {@code @Primary} resolves the ambiguity at injection time,
 * so it doesn't depend on configuration-processing order the way a same-bean-name
 * override or {@code @ConditionalOnMissingBean} on a plain (non-autoconfiguration)
 * {@code @Configuration} class would.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
