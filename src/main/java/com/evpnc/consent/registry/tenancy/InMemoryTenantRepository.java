package com.evpnc.consent.registry.tenancy;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe in-memory {@link TenantRepository} for Wave 1 modular monolith runtime.
 */
@Repository
public class InMemoryTenantRepository implements TenantRepository {

    private final ConcurrentMap<TenantId, TenantRecord> tenants = new ConcurrentHashMap<>();

    @Override
    public TenantRecord save(TenantRecord tenantRecord) {
        tenants.put(tenantRecord.tenantId(), tenantRecord);
        return tenantRecord;
    }

    @Override
    public Optional<TenantRecord> findById(TenantId tenantId) {
        return Optional.ofNullable(tenants.get(tenantId));
    }

    @Override
    public List<TenantRecord> findAll() {
        return List.copyOf(tenants.values());
    }
}
