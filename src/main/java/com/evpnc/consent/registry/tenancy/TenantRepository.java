package com.evpnc.consent.registry.tenancy;

import java.util.List;
import java.util.Optional;

/**
 * Port for storing and resolving tenant lifecycle state.
 */
public interface TenantRepository {

    TenantRecord save(TenantRecord tenantRecord);

    Optional<TenantRecord> findById(TenantId tenantId);

    List<TenantRecord> findAll();
}
