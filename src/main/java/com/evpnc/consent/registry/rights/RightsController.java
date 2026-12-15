package com.evpnc.consent.registry.rights;

import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.net.URI;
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

/**
 * Tenant-isolated REST API for KVKK Art. 11 data-subject rights requests (RC-RIGHTS-*).
 */
@RestController
@RequestMapping("/api/v1/rights/requests")
public class RightsController {

    private static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    private final RightsService rightsService;
    private final TenantRequestResolver tenantRequestResolver;

    public RightsController(
            RightsService rightsService,
            TenantRequestResolver tenantRequestResolver) {
        this.rightsService = Objects.requireNonNull(rightsService, "rightsService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
    }

    @PostMapping
    public ResponseEntity<RightsRequestResponse> submitRequest(
            @RequestHeader HttpHeaders headers,
            @RequestBody SubmitRightsRequestBody request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        RightsService.SubmitRightsRequestResult result = rightsService.submitRequest(
                new RightsService.SubmitRightsRequestCommand(
                        scope.tenantId(),
                        scope.principal(),
                        request.driverRef(),
                        request.rightType(),
                        request.targetGrantIds(),
                        request.reason(),
                        request.preferredLanguage(),
                        request.channel(),
                        idempotencyKey));
        RightsRequest saved = result.request();
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .location(URI.create("/api/v1/rights/requests/" + saved.requestId()))
                .eTag("\"v" + saved.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(RightsRequestResponse.from(saved));
    }

    @GetMapping
    public ResponseEntity<List<RightsRequestResponse>> listRequests(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String driverRef,
            @RequestParam(required = false) RightType rightType,
            @RequestParam(required = false) RightsRequestStatus status) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        List<RightsRequestResponse> items = rightsService
                .listRequests(scope.tenantId(), scope.principal(), driverRef, rightType, status)
                .stream()
                .map(RightsRequestResponse::from)
                .toList();
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(items);
    }

    @GetMapping("/sla-summary")
    public ResponseEntity<RightsService.RightsSlaSummary> summarizeSla(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) Instant asOf) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        RightsService.RightsSlaSummary summary = rightsService.summarizeSla(
                scope.tenantId(), scope.principal(), asOf);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(summary);
    }

    @GetMapping("/{requestId}")
    public ResponseEntity<RightsRequestResponse> getRequest(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID requestId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        RightsRequest request = rightsService.getRequest(scope.tenantId(), scope.principal(), requestId);
        return ResponseEntity.ok()
                .eTag("\"v" + request.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(RightsRequestResponse.from(request));
    }

    @GetMapping("/{requestId}/export")
    public ResponseEntity<RightsService.RightsExportPayload> exportRightsData(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID requestId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        RightsService.RightsExportPayload payload = rightsService.exportRightsData(
                scope.tenantId(), scope.principal(), requestId, page, size);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(payload);
    }

    @PostMapping("/{requestId}/resolve")
    public ResponseEntity<RightsRequestResponse> resolveRequest(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID requestId,
            @RequestBody(required = false) ResolveRightsRequestBody request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String idempotencyKey = headers.getFirst(HEADER_IDEMPOTENCY_KEY);
        RightsRequestStatus targetStatus = request != null ? request.status() : null;
        String resolutionSummary = request != null ? request.resolutionSummary() : null;
        RightsRequest resolved = rightsService.resolveRequest(
                new RightsService.ResolveRightsRequestCommand(
                        scope.tenantId(),
                        scope.principal(),
                        requestId,
                        targetStatus,
                        resolutionSummary,
                        idempotencyKey,
                        scope.correlationId()));
        return ResponseEntity.ok()
                .eTag("\"v" + resolved.version() + "\"")
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(RightsRequestResponse.from(resolved));
    }

    public record SubmitRightsRequestBody(
            String driverRef,
            RightType rightType,
            Set<UUID> targetGrantIds,
            String reason,
            String preferredLanguage,
            ConsentSource channel) {
    }

    public record ResolveRightsRequestBody(
            RightsRequestStatus status,
            String resolutionSummary) {
    }

    public record RightsRequestResponse(
            UUID requestId,
            String tenantId,
            int version,
            String driverRef,
            RightType rightType,
            RightsRequestStatus status,
            Set<UUID> targetGrantIds,
            List<UUID> revokedGrantIds,
            String reason,
            String preferredLanguage,
            ConsentSource channel,
            String handledBy,
            String resolutionSummary,
            Instant submittedAt,
            Instant targetDueAt,
            Instant legalDueAt,
            Instant resolvedAt,
            Instant updatedAt) {

        static RightsRequestResponse from(RightsRequest request) {
            return new RightsRequestResponse(
                    request.requestId(),
                    request.tenantId().value(),
                    request.version(),
                    request.driverRef(),
                    request.rightType(),
                    request.status(),
                    request.targetGrantIds(),
                    request.revokedGrantIds(),
                    request.reason(),
                    request.preferredLanguage(),
                    request.channel(),
                    request.handledBy(),
                    request.resolutionSummary(),
                    request.submittedAt(),
                    request.targetDueAt(),
                    request.legalDueAt(),
                    request.resolvedAt(),
                    request.updatedAt());
        }
    }
}
