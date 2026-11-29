package com.evpnc.consent.registry.rights;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe in-memory {@link RightsRepository} enforcing strict tenant key partitioning.
 */
@Repository
public class InMemoryRightsRepository implements RightsRepository {

    private final AtomicLong sequenceGenerator = new AtomicLong();
    private final ConcurrentMap<TenantRequestKey, StoredRequest> requests = new ConcurrentHashMap<>();
    private final ConcurrentMap<TenantIdempotencyKey, IdempotencyEntry> idempotencyEntries =
            new ConcurrentHashMap<>();

    @Override
    public RightsRequest save(RightsRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        TenantRequestKey key = new TenantRequestKey(request.tenantId(), request.requestId());
        requests.compute(key, (ignored, existing) -> {
            long seq = existing != null ? existing.sequence() : sequenceGenerator.incrementAndGet();
            return new StoredRequest(request, seq);
        });
        return request;
    }

    @Override
    public Optional<RightsRequest> findByTenantAndId(TenantId tenantId, UUID requestId) {
        StoredRequest entry = requests.get(new TenantRequestKey(tenantId, requestId));
        return entry == null ? Optional.empty() : Optional.of(entry.request());
    }

    @Override
    public List<RightsRequest> findByTenant(TenantId tenantId) {
        return requests.values().stream()
                .filter(entry -> entry.request().tenantId().equals(tenantId))
                .sorted(Comparator.comparingLong(StoredRequest::sequence).reversed())
                .map(StoredRequest::request)
                .toList();
    }

    @Override
    public Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey) {
        return Optional.ofNullable(idempotencyEntries.get(new TenantIdempotencyKey(tenantId, scopedKey)));
    }

    @Override
    public void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry) {
        idempotencyEntries.putIfAbsent(new TenantIdempotencyKey(tenantId, scopedKey), entry);
    }

    private record TenantRequestKey(TenantId tenantId, UUID requestId) {
    }

    private record TenantIdempotencyKey(TenantId tenantId, String scopedKey) {
    }

    private record StoredRequest(RightsRequest request, long sequence) {
    }
}
