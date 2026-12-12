package com.evpnc.consent.registry.dashboard.web;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.DashboardSummaryResponse;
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
 * EV PnC business KPI (EV-KPI-01..05) and operational summary dashboard API (CON-41).
 */
@RestController
@RequestMapping({"/api/v1/dashboard", "/v1/dashboard"})
public class DashboardController {

    private final DashboardReadModelService readModelService;
    private final TenantRequestResolver tenantRequestResolver;

    public DashboardController(
            DashboardReadModelService readModelService,
            TenantRequestResolver tenantRequestResolver) {
        this.readModelService = Objects.requireNonNull(readModelService, "readModelService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver, "tenantRequestResolver must not be null");
    }

    @GetMapping("/summary")
    public ResponseEntity<DashboardSummaryResponse> getDashboardSummary(
            @RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(readModelService.getDashboardSummary(scope.tenantId(), scope.principal()));
    }
}
