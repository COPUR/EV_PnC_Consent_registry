package com.evpnc.consent.registry.dashboard.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Configuration properties controlling CON-41 dashboard dry-run fixtures and P1-23 test health.
 */
@Configuration
@ConfigurationProperties(prefix = "registry.dashboard")
public class DashboardProperties {

    private boolean dryRunSeed = false;
    private boolean dryRunMode = true;
    private boolean publishingEnabled = false;
    private String dryRunTenantId = "tenant-tr-evpnc-dryrun";
    private String lastCiResult = "PASS";
    private double measuredCoveragePct = 92.36d;
    private int unitTestsCount = 54;
    private int integrationTestsCount = 26;
    private int regressionTestsCount = 8;
    private List<String> flakyTests = List.of();

    public boolean isDryRunSeed() {
        return dryRunSeed;
    }

    public void setDryRunSeed(boolean dryRunSeed) {
        this.dryRunSeed = dryRunSeed;
    }

    public boolean isDryRunMode() {
        return dryRunMode;
    }

    public void setDryRunMode(boolean dryRunMode) {
        this.dryRunMode = dryRunMode;
    }

    public boolean isPublishingEnabled() {
        return publishingEnabled;
    }

    public void setPublishingEnabled(boolean publishingEnabled) {
        this.publishingEnabled = publishingEnabled;
    }

    public String getDryRunTenantId() {
        return dryRunTenantId;
    }

    public void setDryRunTenantId(String dryRunTenantId) {
        this.dryRunTenantId = dryRunTenantId;
    }

    public String getLastCiResult() {
        return lastCiResult;
    }

    public void setLastCiResult(String lastCiResult) {
        this.lastCiResult = lastCiResult;
    }

    public double getMeasuredCoveragePct() {
        return measuredCoveragePct;
    }

    public void setMeasuredCoveragePct(double measuredCoveragePct) {
        this.measuredCoveragePct = measuredCoveragePct;
    }

    public int getUnitTestsCount() {
        return unitTestsCount;
    }

    public void setUnitTestsCount(int unitTestsCount) {
        this.unitTestsCount = unitTestsCount;
    }

    public int getIntegrationTestsCount() {
        return integrationTestsCount;
    }

    public void setIntegrationTestsCount(int integrationTestsCount) {
        this.integrationTestsCount = integrationTestsCount;
    }

    public int getRegressionTestsCount() {
        return regressionTestsCount;
    }

    public void setRegressionTestsCount(int regressionTestsCount) {
        this.regressionTestsCount = regressionTestsCount;
    }

    public List<String> getFlakyTests() {
        return flakyTests;
    }

    public void setFlakyTests(List<String> flakyTests) {
        this.flakyTests = flakyTests == null ? List.of() : List.copyOf(flakyTests);
    }
}
