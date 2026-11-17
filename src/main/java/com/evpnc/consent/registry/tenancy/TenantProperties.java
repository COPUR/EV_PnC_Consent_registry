package com.evpnc.consent.registry.tenancy;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties governing strict tenant registration checks.
 */
@ConfigurationProperties(prefix = "registry.tenancy")
public class TenantProperties {

    private boolean requireRegistered;

    public boolean isRequireRegistered() {
        return requireRegistered;
    }

    public void setRequireRegistered(boolean requireRegistered) {
        this.requireRegistered = requireRegistered;
    }
}
