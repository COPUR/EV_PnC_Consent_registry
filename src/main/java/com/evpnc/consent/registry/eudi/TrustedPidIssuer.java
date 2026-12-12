package com.evpnc.consent.registry.eudi;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;

/** Trusted tenant-scoped EUDI PID issuer metadata and public JWK (CON-38 / EV-14). */
public record TrustedPidIssuer(
        TenantId tenantId, String issuerId, String displayName, String publicJwkJson,
        String jwkThumbprint, String assuranceLevel, boolean active, Instant updatedAt) {
}
