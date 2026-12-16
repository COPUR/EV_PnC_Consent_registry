package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port for storing and querying tenant-isolated consent grants and revocation events.
 */
public interface GrantRepository {

    ConsentGrant save(ConsentGrant grant);

    Optional<ConsentGrant> findByTenantAndId(TenantId tenantId, UUID grantId);

    List<ConsentGrant> findByTenant(TenantId tenantId);

    List<ConsentGrant> findRecentByTenantAndDriver(TenantId tenantId, String driverRef, int maxResults);

    PagedGrants findPagedByTenantAndDriver(TenantId tenantId, String driverRef, int page, int size);

    List<ConsentGrant> findFiltered(
            TenantId tenantId,
            String driverRef,
            String hubId,
            int page,
            int size);

    List<ConsentGrant> findRecentActiveByTenantAndDriver(TenantId tenantId, String driverRef, int maxResults);

    List<ConsentGrant> findByTenantDriverAndHub(TenantId tenantId, String driverRef, String hubId);

    List<ConsentGrant> findByTenantDriverHubPurpose(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String purposeCode);

    Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey);

    void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry);

    GrantRevokedEvent saveRevocationEvent(GrantRevokedEvent event);

    List<GrantRevokedEvent> findRevocationEventsByTenant(TenantId tenantId);

    List<GrantRevokedEvent> findRevocationEventsByGrantBounded(
            TenantId tenantId,
            UUID grantId,
            int maxResults);

    record IdempotencyEntry(String fingerprint, UUID grantId) {
    }

    record PagedGrants(List<ConsentGrant> grants, boolean hasMore) {
    }
}
