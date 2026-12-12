package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.shared.CanonicalNoticeHasher;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Frozen canonical v1 roaming hubs and processing purposes used as baseline catalogue defaults
 * across tenants (RC-CAT-001..003).
 */
public final class CanonicalCatalogueDefaults {

    public static final TenantId CANONICAL_SCOPE = TenantId.of("canonical-v1");
    public static final Instant SEEDED_AT = Instant.parse("2026-11-01T00:00:00Z");

    private static final Map<String, RoamingHub> CANONICAL_HUBS = buildCanonicalHubs();
    private static final Map<String, ConsentPurpose> CANONICAL_PURPOSES = buildCanonicalPurposes();

    private CanonicalCatalogueDefaults() {
    }

    public static Map<String, RoamingHub> canonicalHubs() {
        return CANONICAL_HUBS;
    }

    public static Map<String, ConsentPurpose> canonicalPurposes() {
        return CANONICAL_PURPOSES;
    }

    public static Map<String, ConsentPurpose> canonicalV1NoticePurposes() {
        Map<String, ConsentPurpose> v1 = new LinkedHashMap<>(CANONICAL_PURPOSES);
        v1.remove("DATA_ACT_VEHICLE_CHARGING_SHARE");
        return Map.copyOf(v1);
    }

    private static Map<String, RoamingHub> buildCanonicalHubs() {
        return Map.of(
                "hubject", new RoamingHub(CANONICAL_SCOPE, "hubject", "Hubject Intercharge", "DE", true, SEEDED_AT),
                "gireve", new RoamingHub(CANONICAL_SCOPE, "gireve", "GIREVE", "FR", true, SEEDED_AT),
                "eclearing", new RoamingHub(CANONICAL_SCOPE, "eclearing", "e-clearing.net", "NL", true, SEEDED_AT),
                "tr-bilateral", new RoamingHub(
                        CANONICAL_SCOPE, "tr-bilateral", "Turkey Bilateral OCPI", "TR", true, SEEDED_AT));
    }

    private static Map<String, ConsentPurpose> buildCanonicalPurposes() {
        Map<String, ConsentPurpose> purposes = new LinkedHashMap<>();
        purposes.put("ROAMING_TOKEN_SYNC", canonicalPurpose("ROAMING_TOKEN_SYNC", "Roaming Token Synchronization",
                "Synchronize pseudonymous OCPI token references to roaming hubs",
                Set.of("OCPI_TOKEN_UID", "CONTRACT_ID")));
        purposes.put("ROAMING_SESSION_AUTH", canonicalPurpose("ROAMING_SESSION_AUTH",
                "Roaming Session Authorization", "Real-time authorization of EV roaming charging sessions",
                Set.of("OCPI_TOKEN_UID", "SESSION_REF", "AUTHORIZATION_REF")));
        purposes.put("PNC_CERTIFICATE_PROVISIONING", canonicalPurpose("PNC_CERTIFICATE_PROVISIONING",
                "Plug and Charge Certificate Provisioning",
                "Provision pseudonymous EMAID contract certificates via hub certificate pool",
                Set.of("EMAID", "PCID_REF")));
        purposes.put("ROAMING_CDR_SETTLEMENT", canonicalPurpose("ROAMING_CDR_SETTLEMENT",
                "Roaming CDR Settlement", "Process pseudonymous charge detail records for roaming settlement",
                Set.of("CDR_REF", "SESSION_REF", "PAYMENT_REF")));
        purposes.put("DATA_ACT_VEHICLE_CHARGING_SHARE", canonicalPurpose("DATA_ACT_VEHICLE_CHARGING_SHARE",
                "EU Data Act Vehicle and Charging Data Sharing",
                "Share pseudonymous connected-vehicle and EV charging data with third parties under consent",
                Set.of("VEHICLE_TELEMETRY_SUMMARY", "CHARGING_SESSION_DATA",
                        "BATTERY_STATE_OF_CHARGE", "CDR_SUMMARY")));
        return Map.copyOf(purposes);
    }

    private static ConsentPurpose canonicalPurpose(
            String purposeCode, String title, String description, Set<String> dataCategories) {
        String noticeVersion = "v1.0.0";
        String noticeHash = CanonicalNoticeHasher.computeHash(purposeCode, noticeVersion, "tr", title, description);
        return new ConsentPurpose(CANONICAL_SCOPE, purposeCode, title, description, dataCategories,
                "EXPLICIT_CONSENT", noticeVersion, noticeHash, true, SEEDED_AT);
    }
}
