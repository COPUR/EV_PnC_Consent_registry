package com.evpnc.consent.registry.dashboard.web;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.OperationalMetricsResponse;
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
 * Operational telemetry endpoint feeding the CON-41 dashboard HealthStrip.
 */
@RestController
@RequestMapping({"/api/v1/metrics", "/v1/metrics"})
public class MetricsController {

    private final DashboardReadModelService readModelService;
    private final TenantRequestResolver tenantRequestResolver;

    public MetricsController(
            DashboardReadModelService readModelService,
            TenantRequestResolver tenantRequestResolver) {
        this.readModelService = Objects.requireNonNull(readModelService, "readModelService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver, "tenantRequestResolver must not be null");
    }

    @GetMapping
    public ResponseEntity<OperationalMetricsResponse> getOperationalMetrics(
            @RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(readModelService.getOperationalMetrics(scope.tenantId(), scope.principal()));
    }
}
