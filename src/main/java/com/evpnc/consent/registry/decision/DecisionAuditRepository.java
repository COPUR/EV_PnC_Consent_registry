package com.evpnc.consent.registry.decision;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;

/**
 * Port for appending and reading per-tenant hash-chained PDP decision audit records.
 */
public interface DecisionAuditRepository {

    String GENESIS_PREV_HASH = "0".repeat(64);

    DecisionAuditRecord append(TenantId tenantId, DecisionResult decision);

    List<DecisionAuditRecord> findByTenant(TenantId tenantId);
}
