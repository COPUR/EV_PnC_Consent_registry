package com.evpnc.consent.registry.tenancy;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Enables configuration properties for the tenancy slice.
 */
@Configuration
@EnableConfigurationProperties(TenantProperties.class)
public class TenancyConfiguration {
}
