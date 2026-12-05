package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Manages tenant-scoped roaming hubs, purposes, and notice hashes (RC-CAT-001..003).
 */
@Service
public class CatalogueService {

    private final CatalogueRepository catalogueRepository;
    private final Clock clock;

    public CatalogueService(CatalogueRepository catalogueRepository, Clock clock) {
        this.catalogueRepository = Objects.requireNonNull(
                catalogueRepository,
                "catalogueRepository must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public RoamingHub registerHub(
            TenantId tenantId,
            String hubId,
            String displayName,
            String jurisdictionCountry,
            boolean active) {
        RoamingHub hub = new RoamingHub(
                tenantId,
                hubId,
                displayName,
                jurisdictionCountry,
                active,
                clock.instant());
        return catalogueRepository.saveHub(hub);
    }

    public ConsentPurpose registerPurpose(
            TenantId tenantId,
            String purposeCode,
            String title,
            String description,
            Set<String> dataCategories,
            String defaultLegalBasis,
            String noticeVersion,
            String noticeContentHash,
            boolean active) {
        ConsentPurpose purpose = new ConsentPurpose(
                tenantId,
                purposeCode,
                title,
                description,
                dataCategories,
                defaultLegalBasis,
                noticeVersion,
                noticeContentHash,
                active,
                clock.instant());
        return catalogueRepository.savePurpose(purpose);
    }

    public Optional<RoamingHub> findHub(TenantId tenantId, String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return Optional.empty();
        }
        return catalogueRepository.findHub(tenantId, hubId);
    }

    public RoamingHub requireActiveHub(TenantId tenantId, String hubId) {
        RoamingHub hub = findHub(tenantId, hubId)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.BAD_REQUEST,
                        "HUB_NOT_FOUND",
                        "Unknown roaming hub: " + hubId));
        if (!hub.active()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "HUB_INACTIVE",
                    "Roaming hub is inactive: " + hub.hubId());
        }
        return hub;
    }

    public Optional<ConsentPurpose> findPurpose(TenantId tenantId, String purposeCode) {
        if (purposeCode == null || purposeCode.isBlank()) {
            return Optional.empty();
        }
        return catalogueRepository.findPurpose(tenantId, purposeCode);
    }

    public ConsentPurpose requireActivePurpose(TenantId tenantId, String purposeCode) {
        ConsentPurpose purpose = findPurpose(tenantId, purposeCode)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.BAD_REQUEST,
                        "PURPOSE_NOT_FOUND",
                        "Unknown consent purpose: " + purposeCode));
        if (!purpose.active()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PURPOSE_INACTIVE",
                    "Consent purpose is inactive: " + purpose.purposeCode());
        }
        return purpose;
    }

    public Set<String> resolveAndValidateDataCategories(
            ConsentPurpose purpose,
            Set<String> requestedCategories) {
        Objects.requireNonNull(purpose, "purpose must not be null");
        if (requestedCategories == null || requestedCategories.isEmpty()) {
            return purpose.dataCategories();
        }
        Map<String, String> allowedByUpper = new LinkedHashMap<>();
        for (String allowed : purpose.dataCategories()) {
            allowedByUpper.put(allowed.trim().toUpperCase(Locale.ROOT), allowed);
        }
        Set<String> resolved = new LinkedHashSet<>();
        for (String category : requestedCategories) {
            if (category == null || category.isBlank()) {
                throw new DomainException(
                        ErrorKind.BAD_REQUEST,
                        "DATA_CATEGORY_NOT_ALLOWED",
                        "Data category '" + category
                                + "' is not defined for purpose " + purpose.purposeCode());
            }
            String matched = allowedByUpper.get(category.trim().toUpperCase(Locale.ROOT));
            if (matched == null) {
                throw new DomainException(
                        ErrorKind.BAD_REQUEST,
                        "DATA_CATEGORY_NOT_ALLOWED",
                        "Data category '" + category
                                + "' is not defined for purpose " + purpose.purposeCode());
            }
            resolved.add(matched);
        }
        return Set.copyOf(resolved);
    }

    public List<RoamingHub> listHubs(TenantId tenantId) {
        return catalogueRepository.findHubsByTenant(tenantId);
    }

    public List<ConsentPurpose> listPurposes(TenantId tenantId) {
        return catalogueRepository.findPurposesByTenant(tenantId);
    }
}
