package com.evpnc.consent.registry.tenancy;

import java.util.Objects;

/**
 * Validated request scope pairing the isolated {@link TenantId}, caller {@link PrincipalContext},
 * and trace correlation identifier.
 */
public record TenantRequestScope(
        TenantId tenantId,
        PrincipalContext principal,
        String correlationId) {

    public TenantRequestScope {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(correlationId, "correlationId must not be null");
    }
}
