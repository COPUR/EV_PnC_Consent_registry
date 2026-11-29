package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
 * Tenant-scoped REST API for inspecting and registering roaming hubs and purposes (RC-CAT-*).
 */
@RestController
@RequestMapping("/api/v1/catalogue")
public class CatalogueController {

    private final CatalogueService catalogueService;
    private final TenantRequestResolver tenantRequestResolver;

    public CatalogueController(
            CatalogueService catalogueService,
            TenantRequestResolver tenantRequestResolver) {
        this.catalogueService = Objects.requireNonNull(
                catalogueService,
                "catalogueService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
    }

    @GetMapping("/hubs")
    public List<RoamingHubResponse> listHubs(@RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return catalogueService.listHubs(scope.tenantId()).stream()
                .map(RoamingHubResponse::from)
                .toList();
    }

    @PostMapping("/hubs")
    public ResponseEntity<RoamingHubResponse> registerHub(
            @RequestHeader HttpHeaders headers,
            @RequestBody RegisterHubRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        boolean active = request.active() == null || request.active();
        RoamingHub saved = catalogueService.registerHub(
                scope.tenantId(),
                request.hubId(),
                request.displayName(),
                request.jurisdictionCountry(),
                active);
        return ResponseEntity.status(HttpStatus.CREATED).body(RoamingHubResponse.from(saved));
    }

    @GetMapping("/purposes")
    public List<ConsentPurposeResponse> listPurposes(@RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        return catalogueService.listPurposes(scope.tenantId()).stream()
                .map(ConsentPurposeResponse::from)
                .toList();
    }

    @PostMapping("/purposes")
    public ResponseEntity<ConsentPurposeResponse> registerPurpose(
            @RequestHeader HttpHeaders headers,
            @RequestBody RegisterPurposeRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        boolean active = request.active() == null || request.active();
        String legalBasis = request.defaultLegalBasis() == null || request.defaultLegalBasis().isBlank()
                ? "EXPLICIT_CONSENT"
                : request.defaultLegalBasis();
        String noticeVersion = request.noticeVersion() == null || request.noticeVersion().isBlank()
                ? "v1.0.0"
                : request.noticeVersion();
        ConsentPurpose saved = catalogueService.registerPurpose(
                scope.tenantId(),
                request.purposeCode(),
                request.title(),
                request.description(),
                request.dataCategories(),
                legalBasis,
                noticeVersion,
                request.noticeContentHash(),
                active);
        return ResponseEntity.status(HttpStatus.CREATED).body(ConsentPurposeResponse.from(saved));
    }

    public record RegisterHubRequest(
            String hubId,
            String displayName,
            String jurisdictionCountry,
            Boolean active) {
    }

    public record RoamingHubResponse(
            String tenantId,
            String hubId,
            String displayName,
            String jurisdictionCountry,
            boolean active) {

        static RoamingHubResponse from(RoamingHub hub) {
            return new RoamingHubResponse(
                    hub.tenantId().value(),
                    hub.hubId(),
                    hub.displayName(),
                    hub.jurisdictionCountry(),
                    hub.active());
        }
    }

    public record RegisterPurposeRequest(
            String purposeCode,
            String title,
            String description,
            Set<String> dataCategories,
            String defaultLegalBasis,
            String noticeVersion,
            String noticeContentHash,
            Boolean active) {
    }

    public record ConsentPurposeResponse(
            String tenantId,
            String purposeCode,
            String title,
            String description,
            Set<String> dataCategories,
            String defaultLegalBasis,
            String noticeVersion,
            String noticeContentHash,
            boolean active) {

        static ConsentPurposeResponse from(ConsentPurpose purpose) {
            return new ConsentPurposeResponse(
                    purpose.tenantId().value(),
                    purpose.purposeCode(),
                    purpose.title(),
                    purpose.description(),
                    purpose.dataCategories(),
                    purpose.defaultLegalBasis(),
                    purpose.noticeVersion(),
                    purpose.noticeContentHash(),
                    purpose.active());
        }
    }
}
