package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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
 * Tenant-scoped REST endpoints for managing KVKK transfer safeguards (RC-LEGAL-001..003).
 */
@RestController
@RequestMapping("/api/v1/safeguards")
public class SafeguardController {

    private static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    private final SafeguardService safeguardService;
    private final TenantRequestResolver tenantRequestResolver;

    public SafeguardController(
            SafeguardService safeguardService,
            TenantRequestResolver tenantRequestResolver) {
        this.safeguardService = Objects.requireNonNull(safeguardService, "safeguardService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
    }

    @GetMapping
    public List<SafeguardResponse> listSafeguards(@RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return safeguardService.listForTenant(scope.tenantId()).stream()
                .map(SafeguardResponse::from)
                .toList();
    }

    @GetMapping("/alerts")
    public ResponseEntity<SafeguardService.SafeguardAlertReport> getSafeguardAlerts(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) Instant asOf,
            @RequestParam(required = false) Integer limit) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        assertCanManageSafeguards(scope);
        SafeguardService.SafeguardAlertReport report = safeguardService.evaluateAlerts(
                scope.tenantId(), asOf, limit);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(report);
    }

    @GetMapping("/{hubId}")
    public SafeguardResponse getSafeguard(
            @RequestHeader HttpHeaders headers,
            @PathVariable String hubId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return SafeguardResponse.from(safeguardService.requireForHub(scope.tenantId(), hubId));
    }

    @PostMapping
    public ResponseEntity<SafeguardResponse> registerSafeguard(
            @RequestHeader HttpHeaders headers,
            @RequestBody RegisterSafeguardRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        assertCanManageSafeguards(scope);
        if (request.mechanism() == null) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SAFEGUARD_MECHANISM_MISSING",
                    "mechanism must not be null");
        }
        SafeguardRecord saved = safeguardService.registerSafeguard(
                new SafeguardService.RegisterSafeguardCommand(
                        scope.tenantId(),
                        request.hubId(),
                        request.jurisdictionCountry(),
                        request.mechanism(),
                        request.contractReference(),
                        request.status(),
                        request.signedAt(),
                        request.kvkkNotifiedAt(),
                        request.effectiveFrom(),
                        request.expiresAt()));
        return ResponseEntity.status(HttpStatus.CREATED).body(SafeguardResponse.from(saved));
    }

    @PostMapping("/{hubId}/notify")
    public ResponseEntity<SafeguardResponse> notifySafeguard(
            @RequestHeader HttpHeaders headers,
            @PathVariable String hubId,
            @RequestBody(required = false) NotifySafeguardRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        assertCanManageSafeguards(scope);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        Instant kvkkNotifiedAt = request != null ? request.kvkkNotifiedAt() : null;
        String boardNotificationReference = request != null ? request.boardNotificationReference() : null;
        SafeguardRecord updated = safeguardService.notifyBoardFiling(
                scope.tenantId(),
                hubId,
                kvkkNotifiedAt,
                boardNotificationReference,
                idempotencyKey);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(SafeguardResponse.from(updated));
    }

    @PostMapping("/{hubId}/revoke")
    public SafeguardResponse revokeSafeguard(
            @RequestHeader HttpHeaders headers,
            @PathVariable String hubId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        assertCanManageSafeguards(scope);
        return SafeguardResponse.from(safeguardService.revokeSafeguard(scope.tenantId(), hubId));
    }

    private static void assertCanManageSafeguards(TenantRequestScope scope) {
        if (scope.principal().role() == PrincipalRole.DRIVER) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "ROLE_NOT_AUTHORIZED",
                    "Driver principals cannot manage KVKK transfer safeguards");
        }
    }

    public record RegisterSafeguardRequest(
            String hubId,
            String jurisdictionCountry,
            SafeguardMechanism mechanism,
            String contractReference,
            SafeguardStatus status,
            Instant signedAt,
            Instant kvkkNotifiedAt,
            Instant effectiveFrom,
            Instant expiresAt) {
    }

    public record NotifySafeguardRequest(
            Instant kvkkNotifiedAt,
            String boardNotificationReference) {
    }

    public record SafeguardResponse(
            UUID safeguardId,
            String tenantId,
            String hubId,
            String jurisdictionCountry,
            SafeguardMechanism mechanism,
            String contractReference,
            SafeguardStatus status,
            Instant signedAt,
            Instant kvkkNotifiedAt,
            String boardNotificationReference,
            Instant effectiveFrom,
            Instant expiresAt,
            Instant updatedAt,
            int version) {

        static SafeguardResponse from(SafeguardRecord record) {
            return new SafeguardResponse(
                    record.safeguardId(),
                    record.tenantId().value(),
                    record.hubId(),
                    record.jurisdictionCountry(),
                    record.mechanism(),
                    record.contractReference(),
                    record.status(),
                    record.signedAt(),
                    record.kvkkNotifiedAt(),
                    record.boardNotificationReference(),
                    record.effectiveFrom(),
                    record.expiresAt(),
                    record.updatedAt(),
                    record.version());
        }
    }
}
