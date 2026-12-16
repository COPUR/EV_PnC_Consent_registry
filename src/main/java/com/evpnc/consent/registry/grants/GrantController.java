package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.receipts.ConsentReceipt;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Tenant-isolated REST API for creating, querying, and revoking consent grants (RC-REV-001).
 */
@RestController
@RequestMapping({"/api/v1/grants", "/v1/grants"})
public class GrantController {

    private static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    private final GrantService grantService;
    private final TenantRequestResolver tenantRequestResolver;
    private final Clock clock;

    public GrantController(
            GrantService grantService,
            TenantRequestResolver tenantRequestResolver,
            Clock clock) {
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @PostMapping
    public ResponseEntity<GrantResponse> createGrant(
            @RequestHeader HttpHeaders headers,
            @RequestBody CreateGrantRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        GrantService.CreateGrantResult result = grantService.createGrant(
                new GrantService.CreateGrantCommand(
                        scope.tenantId(),
                        scope.principal(),
                        request.driverRef(),
                        request.hubId(),
                        request.purposeCode(),
                        request.dataCategories(),
                        request.source(),
                        request.collectionMethod(),
                        request.language(),
                        request.noticeVersion(),
                        request.noticeContentHash(),
                        request.expiresAt(),
                        idempotencyKey));
        ConsentGrant grant = result.grant();
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(grant.grantId())
                .toUri();
        return ResponseEntity.status(status)
                .location(location)
                .eTag("\"v" + grant.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(GrantResponse.from(grant, clock.instant()));
    }

    @GetMapping
    public List<GrantResponse> listGrants(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String driverRef,
            @RequestParam(required = false) String hubId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        Instant now = clock.instant();
        return grantService.listGrants(scope.tenantId(), scope.principal(), driverRef, hubId, page, size)
                .stream()
                .map(grant -> GrantResponse.from(grant, now))
                .toList();
    }

    @GetMapping("/reconfirmations")
    public ResponseEntity<GrantService.PendingReconfirmationsSummary> listPendingReconfirmations(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String driverRef) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        GrantService.PendingReconfirmationsSummary summary = grantService.findPendingReconfirmations(
                scope.tenantId(), scope.principal(), driverRef);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(summary);
    }

    @GetMapping("/{grantId}")
    public ResponseEntity<GrantResponse> getGrant(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID grantId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        ConsentGrant grant = grantService.getGrant(scope.tenantId(), scope.principal(), grantId);
        return ResponseEntity.ok()
                .eTag("\"v" + grant.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(GrantResponse.from(grant, clock.instant()));
    }

    @GetMapping("/{grantId}/history")
    public ResponseEntity<GrantHistoryResponse> getGrantHistory(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID grantId,
            @RequestParam(required = false) Integer limit) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        GrantService.GrantHistorySummary summary = grantService.getGrantHistory(
                scope.tenantId(), scope.principal(), grantId, limit);
        Instant now = clock.instant();
        GrantHistoryResponse body = new GrantHistoryResponse(
                GrantResponse.from(summary.grant(), now),
                summary.receipts(),
                summary.revocationEvents(),
                summary.truncated());
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(body);
    }

    @PostMapping("/{grantId}/revoke")
    public ResponseEntity<GrantResponse> revokeGrant(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID grantId,
            @RequestBody(required = false) RevokeGrantRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        RevocationReasonCode reasonCode = request != null ? request.reasonCode() : null;
        String initiatedBy = request != null ? request.initiatedBy() : null;
        String reasonDetail = request != null ? request.reasonDetail() : null;
        ConsentGrant revoked = grantService.revokeGrant(
                new GrantService.RevokeGrantCommand(
                        scope.tenantId(),
                        scope.principal(),
                        grantId,
                        reasonCode,
                        initiatedBy,
                        reasonDetail,
                        idempotencyKey,
                        scope.correlationId()));
        return ResponseEntity.ok()
                .eTag("\"v" + revoked.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(GrantResponse.from(revoked, clock.instant()));
    }

    @PostMapping("/{grantId}/reconfirm")
    public ResponseEntity<GrantResponse> reconfirmGrant(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID grantId,
            @RequestBody(required = false) ReconfirmGrantRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        ConsentGrant reconfirmed = grantService.reconfirmGrant(
                new GrantService.ReconfirmGrantCommand(
                        scope.tenantId(),
                        scope.principal(),
                        grantId,
                        request != null ? request.expectedNoticeVersion() : null,
                        request != null ? request.expectedNoticeContentHash() : null,
                        request != null ? request.source() : null,
                        request != null ? request.collectionMethod() : null,
                        request != null ? request.language() : null,
                        idempotencyKey));
        return ResponseEntity.ok()
                .eTag("\"v" + reconfirmed.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(GrantResponse.from(reconfirmed, clock.instant()));
    }

    public record ReconfirmGrantRequest(
            String expectedNoticeVersion,
            String expectedNoticeContentHash,
            ConsentSource source,
            CollectionMethod collectionMethod,
            String language) {
    }

    public record CreateGrantRequest(
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> dataCategories,
            ConsentSource source,
            CollectionMethod collectionMethod,
            String language,
            String noticeVersion,
            String noticeContentHash,
            Instant expiresAt) {
    }

    public record RevokeGrantRequest(
            RevocationReasonCode reasonCode,
            String initiatedBy,
            String reasonDetail) {
    }

    public record GrantHistoryResponse(
            GrantResponse grant,
            List<ConsentReceipt> receipts,
            List<GrantRevokedEvent> revocationEvents,
            boolean truncated) {
    }

    public record GrantResponse(
            UUID grantId,
            String tenantId,
            int version,
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> dataCategories,
            GrantStatus status,
            String legalBasis,
            String noticeVersion,
            String noticeContentHash,
            UUID safeguardId,
            SafeguardMechanism safeguardMechanism,
            ConsentSource source,
            CollectionMethod collectionMethod,
            String language,
            UUID latestReceiptId,
            Instant grantedAt,
            Instant expiresAt,
            Instant revokedAt,
            RevocationReasonCode revocationReason,
            String revocationDetail,
            String revokedBy,
            Instant updatedAt) {

        static GrantResponse from(ConsentGrant grant, Instant now) {
            return new GrantResponse(
                    grant.grantId(),
                    grant.tenantId().value(),
                    grant.version(),
                    grant.driverRef(),
                    grant.hubId(),
                    grant.purposeCode(),
                    grant.dataCategories(),
                    grant.effectiveStatusAt(now),
                    grant.legalBasis(),
                    grant.noticeVersion(),
                    grant.noticeContentHash(),
                    grant.safeguardId(),
                    grant.safeguardMechanism(),
                    grant.source(),
                    grant.collectionMethod(),
                    grant.language(),
                    grant.latestReceiptId(),
                    grant.grantedAt(),
                    grant.expiresAt(),
                    grant.revokedAt(),
                    grant.revocationReason(),
                    grant.revocationDetail(),
                    grant.revokedBy(),
                    grant.updatedAt());
        }
    }
}
