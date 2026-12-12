package com.evpnc.consent.registry.grants;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Enables single-loader configuration properties for the ConsentSource port.
 */
@Configuration
@EnableConfigurationProperties(ConsentSourceProperties.class)
public class ConsentSourceConfiguration {
}
