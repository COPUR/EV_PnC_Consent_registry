package com.evpnc.consent.registry.decision;

/**
 * Deterministic PDP evaluation reason codes aligned with decision contract semantics.
 */
public enum DecisionReasonCode {
    GRANT_AND_SAFEGUARD_VALID,
    NO_ACTIVE_GRANT,
    GRANT_REVOKED,
    GRANT_EXPIRED,
    PURPOSE_NOT_CONSENTED,
    DATA_CATEGORY_NOT_CONSENTED,
    NO_VALID_SAFEGUARD,
    SAFEGUARD_SUSPENDED,
    SAFEGUARD_EXPIRED,
    TENANT_MISMATCH,
    STALE_CACHE_FAIL_CLOSED,
    PDP_UNAVAILABLE_FAIL_CLOSED,
    UPSTREAM_CONFLICT_RESTRICTIVE,
    MATERIAL_NOTICE_RECONFIRMATION_REQUIRED
}
