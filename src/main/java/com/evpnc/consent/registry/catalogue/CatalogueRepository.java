package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Optional;

/**
 * Port for querying and persisting tenant-isolated hub and purpose catalogue definitions.
 */
public interface CatalogueRepository {

    RoamingHub saveHub(RoamingHub hub);

    Optional<RoamingHub> findHub(TenantId tenantId, String hubId);

    List<RoamingHub> findHubsByTenant(TenantId tenantId);

    ConsentPurpose savePurpose(ConsentPurpose purpose);

    Optional<ConsentPurpose> findPurpose(TenantId tenantId, String purposeCode);

    List<ConsentPurpose> findPurposesByTenant(TenantId tenantId);
}
