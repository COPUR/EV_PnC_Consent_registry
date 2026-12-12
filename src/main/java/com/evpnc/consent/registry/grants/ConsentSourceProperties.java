package com.evpnc.consent.registry.grants;

import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Single Twelve-Factor loader properties for the ConsentSource boundary (`ADR-0007`, `K-17`).
 */
@ConfigurationProperties(prefix = "registry.consent-source")
public class ConsentSourceProperties {

    private ConsentSource defaultSource = ConsentSource.MOBILE_APP;
    private boolean edevletBridgeEnabled;
    private boolean failClosedConflict = true;

    public ConsentSource getDefaultSource() {
        return defaultSource;
    }

    public void setDefaultSource(ConsentSource defaultSource) {
        this.defaultSource = Objects.requireNonNull(defaultSource, "defaultSource must not be null");
    }

    public boolean isEdevletBridgeEnabled() {
        return edevletBridgeEnabled;
    }

    public void setEdevletBridgeEnabled(boolean edevletBridgeEnabled) {
        this.edevletBridgeEnabled = edevletBridgeEnabled;
    }

    public boolean isFailClosedConflict() {
        return failClosedConflict;
    }

    public void setFailClosedConflict(boolean failClosedConflict) {
        this.failClosedConflict = failClosedConflict;
    }
}
