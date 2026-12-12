package com.evpnc.consent.registry.dashboard.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Application-layer records matching the OpenAPI 3.1.0 contracts for CON-41 dashboard and telemetry.
 */
public final class DashboardModels {

    private DashboardModels() {
    }

    public record TelemetrySnapshot(
            double availabilityPct,
            double latencyP95Ms,
            double latencyP99Ms,
            double errorRatePct,
            long totalRequests,
            long failedRequests) {
    }

    public record JobOutcomesSummary(
            int succeededCount,
            int retryingCount,
            int failedCount,
            boolean dryRun) {
    }

    public record OperationalMetricsResponse(
            double availabilityPct,
            double latencyP95Ms,
            double latencyP99Ms,
            double errorRatePct,
            long totalRequests,
            long failedRequests,
            int propagationQueueDepth,
            int dlqCount,
            int outboxDepth,
            JobOutcomesSummary jobOutcomes,
            Instant measuredAt) {
    }

    public record KpiMetric(
            String kpiId,
            String name,
            String formattedValue,
            double value,
            String unit,
            double deltaPct,
            String targetBand,
            String status,
            String definition,
            String dataSource,
            String owner,
            Instant updatedAt,
            boolean dryRun) {
    }

    public record ContractSummary(
            int activeContractsCount,
            int activeGrantsCount,
            int revokedGrantsCount,
            int dataActConsentsCount,
            int eudiPidBindingsCount,
            double revocationRatePct) {
    }

    public record SessionSummary(
            double authSuccessRatePct,
            int authPermittedCount,
            int authDeniedCount,
            int sessionsCount24h,
            int cdrsCount24h,
            double cdrCaptureMatchPct) {
    }

    public record ChargingSession(
            String sessionId,
            String evseId,
            String driverRef,
            String hubId,
            double kwhDelivered,
            double tariffAedPerKwh,
            double amountAed,
            String cdrStatus,
            Instant startedAt) {
    }

    public record TariffPlan(
            String tariffId,
            String cpoId,
            String hubId,
            double pricePerKwhAed,
            double sessionFeeAed,
            String currency,
            Instant effectiveFrom) {
    }

    public record ChargerFreshnessSummary(
            int totalChargers,
            int freshChargers,
            int staleChargers,
            double freshnessPct,
            int thresholdSeconds) {
    }

    public record InvoiceLoyaltySummary(
            int invoicesCount24h,
            double invoiceAccuracyPct,
            int loyaltyOptInDriversCount,
            int loyaltyPointsRedeemed24h,
            int unconsentedRedemptionsBlocked) {
    }

    public record TestHealthSummary(
            String lastCiResult,
            double measuredCoveragePct,
            int unitTestsCount,
            int integrationTestsCount,
            int regressionTestsCount,
            List<String> flakyTests,
            String owner) {
    }

    public record DashboardSummaryResponse(
            String tenantId,
            boolean dryRun,
            boolean publishingEnabled,
            Instant generatedAt,
            List<KpiMetric> kpis,
            ContractSummary contractSummary,
            SessionSummary sessionSummary,
            List<ChargingSession> sessions,
            List<TariffPlan> tariffs,
            ChargerFreshnessSummary chargerFreshnessSummary,
            InvoiceLoyaltySummary invoiceLoyaltySummary,
            TestHealthSummary testHealth) {
    }

    public record ChargerFreshness(
            String evseId,
            String cpoId,
            double tariffAedPerKwh,
            Instant lastHeartbeatAt,
            int freshnessAgeSec,
            String status) {
    }

    public record ChargerFreshnessListResponse(
            String tenantId,
            int thresholdSeconds,
            int totalChargers,
            int freshChargers,
            int staleChargers,
            double freshnessPct,
            List<ChargerFreshness> chargers) {
    }

    public record DriverWalletCapsResponse(
            String walletId,
            String tenantId,
            String driverRef,
            String emaId,
            String currency,
            BigDecimal perSessionCapAed,
            BigDecimal monthlyCapAed,
            boolean autoChargeEnabled,
            int version,
            Instant updatedAt) {
    }

    public record UpdateDriverWalletCapsRequest(
            BigDecimal perSessionCapAed,
            BigDecimal monthlyCapAed,
            Boolean autoChargeEnabled) {
    }
}
