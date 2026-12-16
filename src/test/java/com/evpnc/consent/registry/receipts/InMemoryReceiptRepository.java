package com.evpnc.consent.registry.receipts;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe in-memory {@link ReceiptRepository} test double keeping immutable receipt history.
 */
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

    @Override
    public PagedReceipts findByTenantAndGrantBounded(TenantId tenantId, UUID grantId, int maxResults) {
        int safeMax = Math.max(1, maxResults);
        List<ConsentReceipt> entries = findAllByTenantAndGrant(tenantId, grantId);
        if (entries.size() <= safeMax) {
            return new PagedReceipts(entries, false);
        }
        return new PagedReceipts(List.copyOf(entries.subList(0, safeMax)), true);
    }

    @Override
    public List<ConsentReceipt> findByTenantAndIds(TenantId tenantId, Collection<UUID> receiptIds) {
        if (receiptIds == null || receiptIds.isEmpty()) {
            return List.of();
        }
        Set<UUID> wanted = new HashSet<>(receiptIds);
        List<ConsentReceipt> matches = new ArrayList<>();
        receiptsByGrant.forEach((key, list) -> {
            if (key.tenantId().equals(tenantId)) {
                for (ConsentReceipt receipt : list) {
                    if (wanted.contains(receipt.receiptId())) {
                        matches.add(receipt);
                    }
                }
            }
        });
        return List.copyOf(matches);
    }

    private record TenantGrantKey(TenantId tenantId, UUID grantId) {
    }
}
