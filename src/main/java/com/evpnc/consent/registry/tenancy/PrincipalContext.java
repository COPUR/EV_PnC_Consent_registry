package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import java.util.Objects;

/**
 * Validated principal bound to a single {@link TenantId} (RC-TEN-002).
 */
public record PrincipalContext(
        TenantId tenantId,
        String principalId,
        PrincipalRole role) {

    public PrincipalContext {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(role, "role must not be null");
        if (principalId == null || principalId.isBlank()) {
            throw new DomainException(
                    ErrorKind.UNAUTHORIZED,
                    "PRINCIPAL_ID_MISSING",
                    "Principal identifier must not be blank");
        }
        principalId = principalId.trim();
    }
}
