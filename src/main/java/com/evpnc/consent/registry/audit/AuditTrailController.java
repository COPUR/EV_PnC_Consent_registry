package com.evpnc.consent.registry.audit;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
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
 * Tenant-isolated REST API for querying the SHA-256 hash-chained audit trail, verifying integrity,
 * and sealing daily WORM object-lock anchors (K-09, RC-AUD-001/002).
 */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditTrailController {

    private static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    private final AuditTrailService auditTrailService;
    private final TenantRequestResolver tenantRequestResolver;

    public AuditTrailController(
            AuditTrailService auditTrailService,
            TenantRequestResolver tenantRequestResolver) {
        this.auditTrailService = Objects.requireNonNull(auditTrailService, "auditTrailService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver, "tenantRequestResolver must not be null");
    }

    @GetMapping("/events")
    public ResponseEntity<AuditTrailRepository.PagedAuditEvents> queryEvents(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String subjectRef,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        AuditTrailRepository.PagedAuditEvents result = auditTrailService.queryEvents(
                scope.tenantId(), scope.principal(), subjectRef, eventType, page, size);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(result);
    }

    @GetMapping("/verify")
    public ResponseEntity<AuditTrailService.ChainVerificationResult> verifyChain(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) Long afterSequence) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        AuditTrailService.ChainVerificationResult result = auditTrailService.verifyChain(
                scope.tenantId(), scope.principal(), afterSequence);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(result);
    }

    @PostMapping("/anchors/daily")
    public ResponseEntity<AuditWormAnchor> anchorDailyWorm(
            @RequestHeader HttpHeaders headers,
            @RequestBody(required = false) AnchorDailyWormRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        LocalDate anchorDate = request != null ? request.anchorDate() : null;
        AuditTrailRepository.AnchorResult result = auditTrailService.anchorDailyWorm(
                scope.tenantId(), scope.principal(), anchorDate, idempotencyKey);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .location(URI.create("/api/v1/audit/anchors/" + result.anchor().anchorDate()))
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(result.anchor());
    }

    @GetMapping("/anchors")
    public ResponseEntity<List<AuditWormAnchor>> listAnchors(@RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        List<AuditWormAnchor> anchors = auditTrailService.listAnchors(scope.tenantId(), scope.principal());
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(anchors);
    }

    @GetMapping("/anchors/{anchorDate}")
    public ResponseEntity<AuditWormAnchor> getAnchorByDate(
            @RequestHeader HttpHeaders headers,
            @PathVariable LocalDate anchorDate) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        AuditWormAnchor anchor = auditTrailService.getAnchorByDate(
                scope.tenantId(), scope.principal(), anchorDate);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(anchor);
    }

    /**
     * Request payload for {@code POST /api/v1/audit/anchors/daily}.
     */
    public record AnchorDailyWormRequest(LocalDate anchorDate) {
    }
}
