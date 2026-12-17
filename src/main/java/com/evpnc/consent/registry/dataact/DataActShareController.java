package com.evpnc.consent.registry.dataact;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for EU Data Act third-party vehicle/charging data sharing (CON-37 / EV-13).
 */
@RestController
@RequestMapping({"/v1/data-act/shares", "/api/v1/data-act/shares"})
public class DataActShareController {

    private final DataActShareService service;
    private final TenantRequestResolver tenantRequestResolver;

    public DataActShareController(DataActShareService service, TenantRequestResolver tenantRequestResolver) {
        this.service = service;
        this.tenantRequestResolver = tenantRequestResolver;
    }

    @PostMapping
    public ResponseEntity<DataActShareService.ShareView> createShare(
            @RequestHeader HttpHeaders headers, @RequestBody CreateShareRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        DataActShareService.CreateShareResult res = service.createShare(
                scope.tenantId(), scope.principal(), headers.getFirst("Idempotency-Key"),
                new DataActShareService.CreateCommand(req.driverRef(), req.vehicleId(), req.recipientId(),
                        req.recipientName(), req.hubId(), req.purposeCode(), req.dataCategories(),
                        req.mandateId(), req.expiresAt()),
                scope.correlationId(), headers.getFirst("traceparent"));
        return ResponseEntity.status(res.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(res.share());
    }

    @GetMapping
    public List<DataActShareService.ShareView> listShares(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String driverRef,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return service.listShares(scope.tenantId(), scope.principal(), driverRef, page, size);
    }

    @GetMapping("/{shareId}")
    public DataActShareService.ShareView getShare(
            @RequestHeader HttpHeaders headers, @PathVariable UUID shareId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return service.getShare(scope.tenantId(), scope.principal(), shareId);
    }

    @PostMapping("/{shareId}/confirm")
    public ResponseEntity<DataActShareService.ShareView> confirmShare(
            @RequestHeader HttpHeaders headers, @PathVariable UUID shareId,
            @RequestBody(required = false) ConfirmShareRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        DataActShareService.ShareView confirmed = service.confirmShare(
                scope.tenantId(), scope.principal(), headers.getFirst("Idempotency-Key"), shareId,
                req == null ? null : req.confirmationChannel(), scope.correlationId(),
                headers.getFirst("traceparent"));
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(confirmed);
    }

    @PostMapping("/{shareId}/access")
    public ResponseEntity<DataActShareService.AccessResult> accessShare(
            @RequestHeader HttpHeaders headers, @PathVariable UUID shareId,
            @RequestBody AccessShareRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        DataActShareService.AccessResult result = service.accessShare(
                scope.tenantId(), scope.principal(), headers.getFirst("Idempotency-Key"), shareId,
                new DataActShareService.AccessCommand(
                        req.recipientId(), req.requestedCategories(), req.mandateId()),
                scope.correlationId(), headers.getFirst("traceparent"));
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(result);
    }

    @PostMapping("/{shareId}/revoke")
    public ResponseEntity<DataActShareService.ShareView> revokeShare(
            @RequestHeader HttpHeaders headers, @PathVariable UUID shareId,
            @RequestBody(required = false) RevokeShareRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        DataActShareService.ShareView revoked = service.revokeShare(
                scope.tenantId(), scope.principal(), shareId, req == null ? null : req.reason(),
                scope.correlationId(), headers.getFirst("traceparent"));
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(revoked);
    }

    public record CreateShareRequest(String driverRef, String vehicleId, String recipientId, String recipientName,
            String hubId, String purposeCode, Set<String> dataCategories, UUID mandateId, Instant expiresAt) {
    }

    public record ConfirmShareRequest(String confirmationChannel) {
    }

    public record AccessShareRequest(String recipientId, Set<String> requestedCategories, UUID mandateId) {
    }

    public record RevokeShareRequest(String reason) {
    }
}
