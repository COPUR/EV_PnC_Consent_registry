package com.evpnc.consent.registry.dashboard.web;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.ChargerFreshnessListResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardReadModelService;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * EVSE charger heartbeat freshness endpoint (EV-KPI-04).
 */
@RestController
@RequestMapping({"/api/v1/telemetry/chargers", "/v1/telemetry/chargers"})
public class TelemetryFreshnessController {

    private final DashboardReadModelService readModelService;
    private final TenantRequestResolver tenantRequestResolver;

    public TelemetryFreshnessController(
            DashboardReadModelService readModelService,
            TenantRequestResolver tenantRequestResolver) {
        this.readModelService = Objects.requireNonNull(readModelService, "readModelService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver, "tenantRequestResolver must not be null");
    }

    @GetMapping("/freshness")
    public ResponseEntity<ChargerFreshnessListResponse> getChargerFreshness(
            @RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(readModelService.getChargerFreshness(scope.tenantId(), scope.principal()));
    }
}
