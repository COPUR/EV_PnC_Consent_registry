package com.evpnc.consent.registry.receipts;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe in-memory {@link ReceiptRepository} keeping immutable receipt history per tenant and grant.
 */
@Repository
public class InMemoryReceiptRepository implements ReceiptRepository {

    private final ConcurrentMap<TenantGrantKey, List<ConsentReceipt>> receiptsByGrant = new ConcurrentHashMap<>();

    @Override
    public ConsentReceipt save(ConsentReceipt receipt) {
        TenantGrantKey key = new TenantGrantKey(TenantId.of(receipt.tenantId()), receipt.grantId());
        receiptsByGrant.compute(key, (ignored, existing) -> {
            List<ConsentReceipt> updated = existing == null
                    ? new ArrayList<>()
                    : new ArrayList<>(existing);
            updated.add(receipt);
            updated.sort(Comparator.comparingInt(ConsentReceipt::version));
            return Collections.unmodifiableList(updated);
        });
        return receipt;
    }

    @Override
    public Optional<ConsentReceipt> findLatestByTenantAndGrant(TenantId tenantId, UUID grantId) {
        List<ConsentReceipt> entries = receiptsByGrant.get(new TenantGrantKey(tenantId, grantId));
        if (entries == null || entries.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(entries.get(entries.size() - 1));
    }

    @Override
    public List<ConsentReceipt> findAllByTenantAndGrant(TenantId tenantId, UUID grantId) {
        List<ConsentReceipt> entries = receiptsByGrant.get(new TenantGrantKey(tenantId, grantId));
        return entries == null ? List.of() : entries;
    }

    private record TenantGrantKey(TenantId tenantId, UUID grantId) {
    }
}
