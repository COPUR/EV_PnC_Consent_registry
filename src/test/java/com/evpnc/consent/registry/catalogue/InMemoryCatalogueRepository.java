package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.shared.CanonicalNoticeHasher;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * In-memory {@link CatalogueRepository} test double containing frozen canonical v1 roaming hubs/purposes
 * plus strictly tenant-isolated overrides and custom entries (RC-CAT-001..003).
 */
public class InMemoryCatalogueRepository implements CatalogueRepository {

    private static final TenantId CANONICAL_SCOPE = TenantId.of("canonical-v1");
    private static final Instant SEEDED_AT = Instant.parse("2026-11-01T00:00:00Z");

    private final ConcurrentMap<TenantKey, RoamingHub> tenantHubs = new ConcurrentHashMap<>();
    private final ConcurrentMap<TenantKey, ConsentPurpose> tenantPurposes = new ConcurrentHashMap<>();
    private final Map<String, RoamingHub> canonicalHubs;
    private final Map<String, ConsentPurpose> canonicalPurposes;

    public InMemoryCatalogueRepository() {
        this.canonicalHubs = buildCanonicalHubs();
        this.canonicalPurposes = buildCanonicalPurposes();
    }

    @Override
    public RoamingHub saveHub(RoamingHub hub) {
        tenantHubs.put(new TenantKey(hub.tenantId(), hub.hubId()), hub);
        return hub;
    }

    @Override
    public Optional<RoamingHub> findHub(TenantId tenantId, String hubId) {
        String normalized = normalizeHubId(hubId);
        RoamingHub tenantEntry = tenantHubs.get(new TenantKey(tenantId, normalized));
        if (tenantEntry != null) {
            return Optional.of(tenantEntry);
        }
        RoamingHub canonical = canonicalHubs.get(normalized);
        if (canonical == null) {
            return Optional.empty();
        }
        return Optional.of(new RoamingHub(
                tenantId,
                canonical.hubId(),
                canonical.displayName(),
                canonical.jurisdictionCountry(),
                canonical.active(),
                canonical.updatedAt()));
    }

    @Override
    public List<RoamingHub> findHubsByTenant(TenantId tenantId) {
        Map<String, RoamingHub> merged = new LinkedHashMap<>();
        canonicalHubs.forEach((key, hub) -> merged.put(key, new RoamingHub(
                tenantId,
                hub.hubId(),
                hub.displayName(),
                hub.jurisdictionCountry(),
                hub.active(),
                hub.updatedAt())));
        tenantHubs.forEach((key, hub) -> {
            if (key.tenantId().equals(tenantId)) {
                merged.put(hub.hubId(), hub);
            }
        });
        return List.copyOf(merged.values());
    }

    @Override
    public ConsentPurpose savePurpose(ConsentPurpose purpose) {
        tenantPurposes.put(new TenantKey(purpose.tenantId(), purpose.purposeCode()), purpose);
        return purpose;
    }

    @Override
    public Optional<ConsentPurpose> findPurpose(TenantId tenantId, String purposeCode) {
        String normalized = normalizePurposeCode(purposeCode);
        ConsentPurpose tenantEntry = tenantPurposes.get(new TenantKey(tenantId, normalized));
        if (tenantEntry != null) {
            return Optional.of(tenantEntry);
        }
        ConsentPurpose canonical = canonicalPurposes.get(normalized);
        if (canonical == null) {
            return Optional.empty();
        }
        return Optional.of(new ConsentPurpose(
                tenantId,
                canonical.purposeCode(),
                canonical.title(),
                canonical.description(),
                canonical.dataCategories(),
                canonical.defaultLegalBasis(),
                canonical.noticeVersion(),
                canonical.noticeContentHash(),
                canonical.active(),
                canonical.updatedAt()));
    }

    @Override
    public List<ConsentPurpose> findPurposesByTenant(TenantId tenantId) {
        Map<String, ConsentPurpose> merged = new LinkedHashMap<>();
        canonicalPurposes.forEach((key, purpose) -> merged.put(key, new ConsentPurpose(
                tenantId,
                purpose.purposeCode(),
                purpose.title(),
                purpose.description(),
                purpose.dataCategories(),
                purpose.defaultLegalBasis(),
                purpose.noticeVersion(),
                purpose.noticeContentHash(),
                purpose.active(),
                purpose.updatedAt())));
        tenantPurposes.forEach((key, purpose) -> {
            if (key.tenantId().equals(tenantId)) {
                merged.put(purpose.purposeCode(), purpose);
            }
        });
        return List.copyOf(merged.values());
    }

    private static String normalizeHubId(String hubId) {
        return hubId == null ? "" : hubId.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizePurposeCode(String purposeCode) {
        return purposeCode == null ? "" : purposeCode.trim().toUpperCase(Locale.ROOT);
    }

    private static Map<String, RoamingHub> buildCanonicalHubs() {
        Map<String, RoamingHub> hubs = new LinkedHashMap<>();
        hubs.put("hubject", new RoamingHub(
                CANONICAL_SCOPE, "hubject", "Hubject Intercharge", "DE", true, SEEDED_AT));
        hubs.put("gireve", new RoamingHub(
                CANONICAL_SCOPE, "gireve", "GIREVE", "FR", true, SEEDED_AT));
        hubs.put("eclearing", new RoamingHub(
                CANONICAL_SCOPE, "eclearing", "e-clearing.net", "NL", true, SEEDED_AT));
        hubs.put("tr-bilateral", new RoamingHub(
                CANONICAL_SCOPE, "tr-bilateral", "Turkey Bilateral OCPI", "TR", true, SEEDED_AT));
        return Map.copyOf(hubs);
    }

    private static Map<String, ConsentPurpose> buildCanonicalPurposes() {
        Map<String, ConsentPurpose> purposes = new LinkedHashMap<>();
        purposes.put("ROAMING_TOKEN_SYNC", canonicalPurpose(
                "ROAMING_TOKEN_SYNC",
                "Roaming Token Synchronization",
                "Synchronize pseudonymous OCPI token references to roaming hubs",
                Set.of("OCPI_TOKEN_UID", "CONTRACT_ID")));
        purposes.put("ROAMING_SESSION_AUTH", canonicalPurpose(
                "ROAMING_SESSION_AUTH",
                "Roaming Session Authorization",
                "Real-time authorization of EV roaming charging sessions",
                Set.of("OCPI_TOKEN_UID", "SESSION_REF", "AUTHORIZATION_REF")));
        purposes.put("PNC_CERTIFICATE_PROVISIONING", canonicalPurpose(
                "PNC_CERTIFICATE_PROVISIONING",
                "Plug and Charge Certificate Provisioning",
                "Provision pseudonymous EMAID contract certificates via hub certificate pool",
                Set.of("EMAID", "PCID_REF")));
        purposes.put("ROAMING_CDR_SETTLEMENT", canonicalPurpose(
                "ROAMING_CDR_SETTLEMENT",
                "Roaming CDR Settlement",
                "Process pseudonymous charge detail records for roaming settlement",
                Set.of("CDR_REF", "SESSION_REF", "PAYMENT_REF")));
        purposes.put("DATA_ACT_VEHICLE_CHARGING_SHARE", canonicalPurpose(
                "DATA_ACT_VEHICLE_CHARGING_SHARE",
                "EU Data Act Vehicle and Charging Data Sharing",
                "Share pseudonymous connected-vehicle and EV charging data with third parties under consent",
                Set.of("VEHICLE_TELEMETRY_SUMMARY", "CHARGING_SESSION_DATA",
                        "BATTERY_STATE_OF_CHARGE", "CDR_SUMMARY")));
        return Map.copyOf(purposes);
    }

    private static ConsentPurpose canonicalPurpose(
            String purposeCode,
            String title,
            String description,
            Set<String> dataCategories) {
        String noticeVersion = "v1.0.0";
        String noticeHash = CanonicalNoticeHasher.computeHash(
                purposeCode,
                noticeVersion,
                "tr",
                title,
                description);
        return new ConsentPurpose(
                CANONICAL_SCOPE,
                purposeCode,
                title,
                description,
                dataCategories,
                "EXPLICIT_CONSENT",
                noticeVersion,
                noticeHash,
                true,
                SEEDED_AT);
    }

    private record TenantKey(TenantId tenantId, String key) {
    }
}
