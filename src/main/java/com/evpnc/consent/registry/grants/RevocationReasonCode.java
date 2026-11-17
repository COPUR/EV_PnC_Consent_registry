package com.evpnc.consent.registry.grants;

/**
 * Reason code recorded when a roaming consent grant is withdrawn or terminated (RC-REV-001).
 */
public enum RevocationReasonCode {
    USER_WITHDREW_CONSENT,
    DPO_ORDER,
    UPSTREAM_EDEVLET_REVOKED,
    VEHICLE_SOLD,
    TENANT_TERMINATED
}
