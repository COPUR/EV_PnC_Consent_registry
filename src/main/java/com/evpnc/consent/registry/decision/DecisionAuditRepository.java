package com.evpnc.consent.registry.decision;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;

/**
 * Port for appending and reading per-tenant hash-chained PDP decision audit records.
 */
public interface DecisionAuditRepository {

    DecisionAuditRecord append(TenantId tenantId, DecisionResult decision);

    List<DecisionAuditRecord> findByTenant(TenantId tenantId);
}
