package com.evpnc.consent.registry.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.ChargerFreshnessListResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.DashboardSummaryResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.DriverWalletCapsResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.OperationalMetricsResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.TelemetrySnapshot;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.UpdateDriverWalletCapsRequest;
import com.evpnc.consent.registry.dashboard.application.DashboardReadModelService;
import com.evpnc.consent.registry.dashboard.infrastructure.DashboardTelemetryTracker;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties = "con.auth.enabled=true")
@ActiveProfiles("test")
class DashboardReadModelServiceTest {

    private static final TenantId TENANT = new TenantId("tenant-p1-dash");

    @Autowired
    private DashboardReadModelService dashboardService;

    @Autowired
    private DashboardTelemetryTracker telemetryTracker;

    @Autowired
    private TenantScopeService tenantScopeService;

    @Test
    void dryRunReadModelProducesLiveKpisRoleIsolationAndTelemetry() {
        dashboardService.seedDryRunTenant(TENANT);
        PrincipalContext operator = new PrincipalContext(TENANT, "op-user", PrincipalRole.EMSP_SERVICE);
        PrincipalContext driver = new PrincipalContext(TENANT, "drv_pnc_001", PrincipalRole.DRIVER);
        PrincipalContext otherDriver = new PrincipalContext(TENANT, "drv_pnc_002", PrincipalRole.DRIVER);

        telemetryTracker.recordSample(12.5d, false);
        telemetryTracker.recordSample(42.0d, true);
        TelemetrySnapshot snap = telemetryTracker.snapshot();
        assertThat(snap.totalRequests()).isGreaterThanOrEqualTo(2L);
        assertThat(snap.failedRequests()).isGreaterThanOrEqualTo(1L);

        OperationalMetricsResponse metrics = dashboardService.getOperationalMetrics(TENANT, operator);
        assertThat(metrics.availabilityPct()).isGreaterThan(0.0d);
        assertThat(metrics.jobOutcomes().succeededCount()).isGreaterThanOrEqualTo(0);

        DashboardSummaryResponse opSummary = dashboardService.getDashboardSummary(TENANT, operator);
        assertThat(opSummary.kpis()).hasSize(5);
        assertThat(opSummary.kpis().getFirst().kpiId()).isEqualTo("EV-KPI-01");
        assertThat(opSummary.kpis().getFirst().formattedValue()).contains("grants").contains("DataAct");
        assertThat(opSummary.contractSummary().activeGrantsCount()).isEqualTo(9);
        assertThat(opSummary.contractSummary().revokedGrantsCount()).isEqualTo(1);
        assertThat(opSummary.contractSummary().dataActConsentsCount()).isEqualTo(3);
        assertThat(opSummary.contractSummary().eudiPidBindingsCount()).isEqualTo(1);
        assertThat(opSummary.contractSummary().revocationRatePct()).isEqualTo(10.0d);
        assertThat(opSummary.sessions()).hasSize(12);
        assertThat(opSummary.testHealth().lastCiResult()).isEqualTo("PASS");

        DashboardSummaryResponse drvSummary = dashboardService.getDashboardSummary(TENANT, driver);
        assertThat(drvSummary.sessions()).hasSize(2)
                .allMatch(s -> "drv_pnc_001".equals(s.driverRef()));

        ChargerFreshnessListResponse freshness = dashboardService.getChargerFreshness(TENANT, operator);
        assertThat(freshness.chargers()).hasSize(50);
        assertThat(freshness.freshChargers()).isEqualTo(49);
        assertThat(freshness.staleChargers()).isEqualTo(1);

        assertThatThrownBy(() -> dashboardService.getChargerFreshness(TENANT, driver))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.FORBIDDEN);

        assertThatThrownBy(() -> dashboardService.getWalletCaps(TENANT, otherDriver, "wallet-ae-xbk-0091"))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.FORBIDDEN);

        TenantId emptyTenant = new TenantId("tenant-p1-empty");
        tenantScopeService.registerTenant(emptyTenant, "Empty Tenant");
        DashboardSummaryResponse emptySummary = dashboardService.getDashboardSummary(
                emptyTenant, new PrincipalContext(emptyTenant, "op-empty", PrincipalRole.EMSP_SERVICE));
        assertThat(emptySummary.contractSummary().revocationRatePct()).isZero();
    }

    @Test
    void walletCapsUpdateSupportsIdempotentReplayAndDetectsConflictsAndValidation() {
        dashboardService.seedDryRunTenant(TENANT);
        PrincipalContext driver = new PrincipalContext(TENANT, "drv_pnc_001", PrincipalRole.DRIVER);

        DriverWalletCapsResponse initial = dashboardService.getWalletCaps(TENANT, driver, "wallet-ae-xbk-0091");
        assertThat(initial.walletId()).isEqualTo("wallet-ae-xbk-0091");

        UpdateDriverWalletCapsRequest update = new UpdateDriverWalletCapsRequest(
                new BigDecimal("180.00"), new BigDecimal("1500.00"), true);
        DriverWalletCapsResponse saved = dashboardService.updateWalletCaps(
                TENANT, driver, "wallet-ae-xbk-0091", update, "idem-p1-0001");
        assertThat(saved.perSessionCapAed()).isEqualByComparingTo("180.00");
        assertThat(saved.monthlyCapAed()).isEqualByComparingTo("1500.00");

        DriverWalletCapsResponse replayed = dashboardService.updateWalletCaps(
                TENANT, driver, "wallet-ae-xbk-0091", update, "idem-p1-0001");
        assertThat(replayed.version()).isEqualTo(saved.version());

        UpdateDriverWalletCapsRequest conflicting = new UpdateDriverWalletCapsRequest(
                new BigDecimal("200.00"), new BigDecimal("1500.00"), true);
        assertThatThrownBy(() -> dashboardService.updateWalletCaps(
                TENANT, driver, "wallet-ae-xbk-0091", conflicting, "idem-p1-0001"))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.CONFLICT);

        assertThatThrownBy(() -> dashboardService.updateWalletCaps(
                TENANT, driver, "wallet-ae-xbk-0091",
                new UpdateDriverWalletCapsRequest(new BigDecimal("600.00"), new BigDecimal("400.00"), true),
                "idem-p1-0002"))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.BAD_REQUEST);

        assertThatThrownBy(() -> dashboardService.updateWalletCaps(
                TENANT, driver, "wallet-ae-xbk-0091", update, "bad"))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.BAD_REQUEST);

        assertThatThrownBy(() -> dashboardService.getWalletCaps(TENANT, driver, "wallet-missing"))
                .isInstanceOf(DomainException.class)
                .extracting(ex -> ((DomainException) ex).getErrorKind())
                .isEqualTo(ErrorKind.NOT_FOUND);
    }
}
