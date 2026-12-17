package com.evpnc.consent.registry.eudi;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.time.Instant;
import java.util.List;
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
 * REST endpoints for EUDI Wallet PID identity binding under eIDAS 2.0 ARF legal basis
 * (CON-38 / EV-14; not GDPR consent).
 */
@RestController
@RequestMapping({"/v1/identity/eudi", "/api/v1/identity/eudi"})
public class EudiIdentityController {

    private final EudiIdentityService service;
    private final TenantRequestResolver tenantRequestResolver;

    public EudiIdentityController(EudiIdentityService service, TenantRequestResolver tenantRequestResolver) {
        this.service = service;
        this.tenantRequestResolver = tenantRequestResolver;
    }

    @PostMapping("/issuers")
    public ResponseEntity<IssuerResponse> registerIssuer(
            @RequestHeader HttpHeaders headers, @RequestBody RegisterIssuerRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        TrustedPidIssuer saved = service.registerIssuer(scope.tenantId(), scope.principal(),
                new EudiIdentityService.RegisterIssuerCmd(
                        req.issuerId(), req.displayName(), req.publicJwkJson(),
                        req.assuranceLevel(), req.active()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(IssuerResponse.from(saved));
    }

    @GetMapping("/issuers")
    public List<IssuerResponse> listIssuers(@RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return service.listIssuers(scope.tenantId(), scope.principal()).stream()
                .map(IssuerResponse::from).toList();
    }

    @PostMapping("/bindings")
    public ResponseEntity<EudiIdentityService.BindingView> bindIdentity(
            @RequestHeader HttpHeaders headers, @RequestBody BindIdentityRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        EudiIdentityService.BindResult res = service.bindIdentity(
                scope.tenantId(), scope.principal(), headers.getFirst("Idempotency-Key"),
                new EudiIdentityService.BindCmd(
                        req.driverRef(), req.emaid(), req.sdJwtPresentation(), req.nonce(), req.mandateId()),
                scope.correlationId(), headers.getFirst("traceparent"));
        return ResponseEntity.status(res.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(res.binding());
    }

    @GetMapping("/bindings")
    public List<EudiIdentityService.BindingView> listBindings(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String driverRef,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return service.listBindings(scope.tenantId(), scope.principal(), driverRef, page, size);
    }

    @GetMapping("/bindings/{bindingId}")
    public EudiIdentityService.BindingView getBinding(
            @RequestHeader HttpHeaders headers, @PathVariable UUID bindingId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return service.getBinding(scope.tenantId(), scope.principal(), bindingId);
    }

    @PostMapping("/bindings/{bindingId}/revoke")
    public ResponseEntity<EudiIdentityService.BindingView> revokeBinding(
            @RequestHeader HttpHeaders headers, @PathVariable UUID bindingId,
            @RequestBody(required = false) RevokeBindingRequest req) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        EudiIdentityService.BindingView revoked = service.revokeBinding(
                scope.tenantId(), scope.principal(), bindingId, req == null ? null : req.reason(),
                scope.correlationId(), headers.getFirst("traceparent"));
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(revoked);
    }

    public record RegisterIssuerRequest(
            String issuerId, String displayName, String publicJwkJson, String assuranceLevel, Boolean active) {
    }

    public record BindIdentityRequest(
            String driverRef, String emaid, String sdJwtPresentation, String nonce, UUID mandateId) {
    }

    public record RevokeBindingRequest(String reason) {
    }

    public record IssuerResponse(String issuerId, String displayName, String jwkThumbprint,
            String assuranceLevel, boolean active, Instant updatedAt) {

        static IssuerResponse from(TrustedPidIssuer i) {
            return new IssuerResponse(i.issuerId(), i.displayName(), i.jwkThumbprint(),
                    i.assuranceLevel(), i.active(), i.updatedAt());
        }
    }
}
