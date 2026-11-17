package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe in-memory {@link SafeguardRepository} scoped strictly by {@link TenantId}.
 */
@Repository
public class InMemorySafeguardRepository implements SafeguardRepository {

    private final ConcurrentMap<TenantHubKey, SafeguardRecord> records = new ConcurrentHashMap<>();

    @Override
    public SafeguardRecord save(SafeguardRecord record) {
        records.put(new TenantHubKey(record.tenantId(), record.hubId()), record);
        return record;
    }

    @Override
    public Optional<SafeguardRecord> findByTenantAndHub(TenantId tenantId, String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return Optional.empty();
        }
        String normalizedHubId = hubId.trim().toLowerCase(Locale.ROOT);
        return Optional.ofNullable(records.get(new TenantHubKey(tenantId, normalizedHubId)));
    }

    @Override
    public List<SafeguardRecord> findByTenant(TenantId tenantId) {
        return records.values().stream()
                .filter(record -> record.tenantId().equals(tenantId))
                .toList();
    }

    private record TenantHubKey(TenantId tenantId, String hubId) {
    }
}
