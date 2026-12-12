package com.evpnc.consent.registry.dashboard.web;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.DriverWalletCapsResponse;
import com.evpnc.consent.registry.dashboard.application.DashboardModels.UpdateDriverWalletCapsRequest;
import com.evpnc.consent.registry.dashboard.application.DashboardReadModelService;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant-isolated and driver-ownership-checked Plug and Charge wallet spend-cap endpoints (EV-J1).
 */
@RestController
@RequestMapping({"/api/v1/driver/wallet-caps", "/v1/driver/wallet-caps"})
public class DriverWalletCapsController {

    private static final Pattern W3C_TRACEPARENT = Pattern.compile(
            "^00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$");

    private final DashboardReadModelService readModelService;
    private final TenantRequestResolver tenantRequestResolver;

    public DriverWalletCapsController(
            DashboardReadModelService readModelService,
            TenantRequestResolver tenantRequestResolver) {
        this.readModelService = Objects.requireNonNull(readModelService, "readModelService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver, "tenantRequestResolver must not be null");
    }

    @GetMapping("/{walletId}")
    public ResponseEntity<DriverWalletCapsResponse> getWalletCaps(
            @RequestHeader HttpHeaders headers,
            @PathVariable String walletId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(readModelService.getWalletCaps(scope.tenantId(), scope.principal(), walletId));
    }

    @PutMapping("/{walletId}")
    public ResponseEntity<DriverWalletCapsResponse> updateWalletCaps(
            @RequestHeader HttpHeaders headers,
            @PathVariable String walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestBody(required = false) UpdateDriverWalletCapsRequest request) {
        if (traceparent != null && !W3C_TRACEPARENT.matcher(traceparent.trim()).matches()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "INVALID_TRACEPARENT",
                    "traceparent header must follow W3C format with non-zero trace-id and parent-id");
        }
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        DriverWalletCapsResponse updated = readModelService.updateWalletCaps(
                scope.tenantId(), scope.principal(), walletId, request, idempotencyKey);
        return ResponseEntity.ok()
                .eTag("\"v" + updated.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(updated);
    }
}
