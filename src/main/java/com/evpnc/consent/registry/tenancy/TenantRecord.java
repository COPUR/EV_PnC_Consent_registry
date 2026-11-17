package com.evpnc.consent.registry.tenancy;

import java.time.Instant;
import java.util.Objects;

/**
 * Registered tenant metadata record.
 */
public record TenantRecord(
        TenantId tenantId,
        String displayName,
        TenantStatus status,
        Instant createdAt) {

    public TenantRecord {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(displayName, "displayName must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public boolean isActive() {
        return status == TenantStatus.ACTIVE;
    }

    public TenantRecord suspend() {
        return new TenantRecord(tenantId, displayName, TenantStatus.SUSPENDED, createdAt);
    }
}
