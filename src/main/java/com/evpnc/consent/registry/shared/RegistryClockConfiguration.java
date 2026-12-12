package com.evpnc.consent.registry.shared;

import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides a shared microsecond-precision UTC {@link Clock} bean matching PostgreSQL
 * {@code TIMESTAMPTZ} resolution so persisted timestamps round-trip without truncation drift.
 */
@Configuration
public class RegistryClockConfiguration {

    @Bean
    Clock registryClock() {
        return Clock.tick(Clock.systemUTC(), Duration.ofNanos(1000));
    }
}
