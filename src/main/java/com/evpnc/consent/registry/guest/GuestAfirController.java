package com.evpnc.consent.registry.guest;

import com.evpnc.consent.registry.guest.GuestAfirModels.AdHocChannelResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.CreateGuestQuoteRequest;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestCaptureRequest;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestPreauthRequest;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestPreauthResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestQuoteResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.PublishAdHocChannelRequest;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST boundary for CON-36 / EV-J3 AFIR guest ad-hoc transparent pricing, preauth, and capture. */
@RestController
@RequestMapping({"/v1/guest", "/api/v1/guest"})
public class GuestAfirController {

    private final GuestAfirService service;
    private final TenantRequestResolver tenantRequestResolver;

    public GuestAfirController(GuestAfirService service, TenantRequestResolver tenantRequestResolver) {
        this.service = Objects.requireNonNull(service, "service must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver, "tenantRequestResolver must not be null");
    }

    @PutMapping("/evses/{evseUid}/channel")
    public ResponseEntity<AdHocChannelResponse> publishChannel(
            @RequestHeader HttpHeaders headers,
            @PathVariable String evseUid,
            @RequestBody(required = false) PublishAdHocChannelRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(service.publishChannel(scope.tenantId(), scope.principal(), evseUid, request));
    }

    @GetMapping("/evses/{evseUid}/channel")
    public ResponseEntity<AdHocChannelResponse> getChannel(
            @RequestHeader HttpHeaders headers,
            @PathVariable String evseUid) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(service.getChannel(scope.tenantId(), scope.principal(), evseUid));
    }

    @PostMapping("/quotes")
    public ResponseEntity<GuestQuoteResponse> createQuote(
            @RequestHeader HttpHeaders headers,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestBody(required = false) CreateGuestQuoteRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(service.createQuote(scope.tenantId(), scope.principal(), request, idempotencyKey, traceparent));
    }

    @PostMapping("/preauthorizations")
    public ResponseEntity<GuestPreauthResponse> preauthorize(
            @RequestHeader HttpHeaders headers,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestBody(required = false) GuestPreauthRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(service.preauthorize(
                        scope.tenantId(), scope.principal(), request, idempotencyKey,
                        scope.correlationId(), traceparent));
    }

    @PostMapping("/preauthorizations/{preauthId}/capture")
    public ResponseEntity<GuestPreauthResponse> capture(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID preauthId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestBody(required = false) GuestCaptureRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(service.capture(
                        scope.tenantId(), scope.principal(), preauthId, request, idempotencyKey,
                        scope.correlationId(), traceparent));
    }
}
