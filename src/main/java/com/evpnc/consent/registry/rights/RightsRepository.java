package com.evpnc.consent.registry.rights;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port for storing and querying tenant-isolated data-subject rights requests.
 */
public interface RightsRepository {

    RightsRequest save(RightsRequest request);

    Optional<RightsRequest> findByTenantAndId(TenantId tenantId, UUID requestId);

    List<RightsRequest> findByTenant(TenantId tenantId);

    Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey);

    void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry);

    record IdempotencyEntry(String fingerprint, UUID requestId) {
    }
}
