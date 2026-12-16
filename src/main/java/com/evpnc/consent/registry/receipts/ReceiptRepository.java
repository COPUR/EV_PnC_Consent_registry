package com.evpnc.consent.registry.receipts;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port for persisting and querying tenant-isolated consent receipts.
 */
public interface ReceiptRepository {

    ConsentReceipt save(ConsentReceipt receipt);

    Optional<ConsentReceipt> findLatestByTenantAndGrant(TenantId tenantId, UUID grantId);

    List<ConsentReceipt> findAllByTenantAndGrant(TenantId tenantId, UUID grantId);

    PagedReceipts findByTenantAndGrantBounded(TenantId tenantId, UUID grantId, int maxResults);

    List<ConsentReceipt> findByTenantAndIds(TenantId tenantId, Collection<UUID> receiptIds);

    record PagedReceipts(List<ConsentReceipt> receipts, boolean hasMore) {
    }
}
