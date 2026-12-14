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
    private boolean endpointEnabled = true;
    private int maxSourceEventIdLength = 128;
    private int maxActiveRevokeBatch = 50;
    private int maxQueriesPerIngest = 12;
    private int maxQueriesPerEvaluate = 5;
    private long maxDecisionLatencyMs = 500L;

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

    public boolean isEndpointEnabled() {
        return endpointEnabled;
    }

    public void setEndpointEnabled(boolean endpointEnabled) {
        this.endpointEnabled = endpointEnabled;
    }

    public int getMaxSourceEventIdLength() {
        return maxSourceEventIdLength;
    }

    public void setMaxSourceEventIdLength(int maxSourceEventIdLength) {
        this.maxSourceEventIdLength = Math.max(1, maxSourceEventIdLength);
    }

    public int getMaxActiveRevokeBatch() {
        return maxActiveRevokeBatch;
    }

    public void setMaxActiveRevokeBatch(int maxActiveRevokeBatch) {
        this.maxActiveRevokeBatch = Math.max(1, maxActiveRevokeBatch);
    }

    public int getMaxQueriesPerIngest() {
        return maxQueriesPerIngest;
    }

    public void setMaxQueriesPerIngest(int maxQueriesPerIngest) {
        this.maxQueriesPerIngest = Math.max(1, maxQueriesPerIngest);
    }

    public int getMaxQueriesPerEvaluate() {
        return maxQueriesPerEvaluate;
    }

    public void setMaxQueriesPerEvaluate(int maxQueriesPerEvaluate) {
        this.maxQueriesPerEvaluate = Math.max(1, maxQueriesPerEvaluate);
    }

    public long getMaxDecisionLatencyMs() {
        return maxDecisionLatencyMs;
    }

    public void setMaxDecisionLatencyMs(long maxDecisionLatencyMs) {
        this.maxDecisionLatencyMs = Math.max(1L, maxDecisionLatencyMs);
    }
}
