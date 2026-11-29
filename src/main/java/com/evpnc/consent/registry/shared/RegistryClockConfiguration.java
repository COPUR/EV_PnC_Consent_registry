package com.evpnc.consent.registry.shared;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides a shared UTC {@link Clock} bean so time-dependent checks remain deterministic in tests.
 */
@Configuration
public class RegistryClockConfiguration {

    @Bean
    Clock registryClock() {
        return Clock.systemUTC();
    }
}
