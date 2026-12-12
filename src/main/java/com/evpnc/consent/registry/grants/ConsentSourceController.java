package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OpenAPI-aligned REST boundary (`/v1/consent-sources/**`) for {@link ConsentSourcePort} (`CON-15`).
 */
@RestController
@RequestMapping({"/api/v1/consent-sources", "/v1/consent-sources"})
public class ConsentSourceController {

    private final ConsentSourcePort consentSourcePort;
    private final TenantRequestResolver tenantRequestResolver;

    public ConsentSourceController(
            ConsentSourcePort consentSourcePort,
            TenantRequestResolver tenantRequestResolver) {
        this.consentSourcePort = Objects.requireNonNull(consentSourcePort, "consentSourcePort must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
    }

    @GetMapping("/status")
    public ResponseEntity<ConsentSourcePort.SourceStatus> getStatus(@RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(consentSourcePort.status());
    }

    @PostMapping("/events")
    public ResponseEntity<ConsentSourceEventResponse> ingestEvent(
            @RequestHeader HttpHeaders headers,
            @RequestBody ConsentSourceEventRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst("Idempotency-Key");
        ConsentSourcePort.IngestResult result = consentSourcePort.ingest(
                new ConsentSourcePort.ConsentSourceCommand(
                        scope.tenantId(),
                        scope.principal(),
                        request.sourceEventId(),
                        request.source(),
                        request.action(),
                        request.collectionMethod(),
                        request.driverRef(),
                        request.hubId(),
                        request.purposeCode(),
                        request.dataCategories(),
                        request.language(),
                        request.noticeVersion(),
                        request.noticeContentHash(),
                        request.revocationReason(),
                        request.revocationDetail(),
                        request.expiresAt(),
                        idempotencyKey,
                        scope.correlationId()));
        ConsentGrant grant = result.grant();
        boolean created = request.action() == ConsentSourcePort.SourceAction.GRANT && !result.deduplicated();
        HttpStatus status = created ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(new ConsentSourceEventResponse(
                        request.sourceEventId(),
                        grant.source(),
                        request.action(),
                        grant.grantId(),
                        grant.status(),
                        grant.latestReceiptId(),
                        result.deduplicated(),
                        result.mostRestrictiveApplied(),
                        result.affectedGrants(),
                        grant.updatedAt()));
    }

    public record ConsentSourceEventRequest(
            String sourceEventId,
            ConsentSource source,
            ConsentSourcePort.SourceAction action,
            CollectionMethod collectionMethod,
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> dataCategories,
            String language,
            String noticeVersion,
            String noticeContentHash,
            RevocationReasonCode revocationReason,
            String revocationDetail,
            Instant expiresAt) {
    }

    public record ConsentSourceEventResponse(
            String sourceEventId,
            ConsentSource source,
            ConsentSourcePort.SourceAction action,
            UUID grantId,
            GrantStatus status,
            UUID receiptId,
            boolean deduplicated,
            boolean mostRestrictiveApplied,
            int affectedGrants,
            Instant updatedAt) {
    }
}
