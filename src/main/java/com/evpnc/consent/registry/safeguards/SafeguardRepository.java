package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Optional;

/**
 * Port for storing and querying tenant-isolated KVKK safeguard records.
 */
public interface SafeguardRepository {

    SafeguardRecord save(SafeguardRecord record);

    Optional<SafeguardRecord> findByTenantAndHub(TenantId tenantId, String hubId);

    List<SafeguardRecord> findByTenant(TenantId tenantId);
}
