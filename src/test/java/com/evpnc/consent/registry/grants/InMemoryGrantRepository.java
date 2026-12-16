package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe in-memory {@link GrantRepository} test double enforcing strict tenant key partitioning.
 */
public class InMemoryGrantRepository implements GrantRepository {

    private final AtomicLong sequenceGenerator = new AtomicLong();
    private final ConcurrentMap<TenantGrantKey, StoredGrant> grants = new ConcurrentHashMap<>();
    private final ConcurrentMap<TenantIdempotencyKey, IdempotencyEntry> idempotencyEntries =
            new ConcurrentHashMap<>();
    private final ConcurrentMap<TenantId, List<GrantRevokedEvent>> revocationEvents = new ConcurrentHashMap<>();

    @Override
    public ConsentGrant save(ConsentGrant grant) {
        TenantGrantKey key = new TenantGrantKey(grant.tenantId(), grant.grantId());
        grants.compute(key, (ignored, existing) -> {
            long seq = existing != null ? existing.createdSequence() : sequenceGenerator.incrementAndGet();
            return new StoredGrant(grant, seq);
        });
        return grant;
    }

    @Override
    public Optional<ConsentGrant> findByTenantAndId(TenantId tenantId, UUID grantId) {
        StoredGrant entry = grants.get(new TenantGrantKey(tenantId, grantId));
        return entry == null ? Optional.empty() : Optional.of(entry.grant());
    }

    @Override
    public List<ConsentGrant> findByTenant(TenantId tenantId) {
        return grants.values().stream()
                .filter(entry -> entry.grant().tenantId().equals(tenantId))
                .sorted(Comparator.comparingLong(StoredGrant::createdSequence).reversed())
                .map(StoredGrant::grant)
                .toList();
    }

    @Override
    public List<ConsentGrant> findRecentByTenantAndDriver(TenantId tenantId, String driverRef, int maxResults) {
        return findPagedByTenantAndDriver(tenantId, driverRef, 0, maxResults).grants();
    }

    @Override
    public PagedGrants findPagedByTenantAndDriver(TenantId tenantId, String driverRef, int page, int size) {
        String normalizedDriver = driverRef.trim();
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, size);
        long offset = (long) safePage * safeSize;
        List<ConsentGrant> fetched = grants.values().stream()
                .filter(entry -> entry.grant().tenantId().equals(tenantId)
                        && entry.grant().driverRef().equals(normalizedDriver))
                .sorted(Comparator.comparingLong(StoredGrant::createdSequence).reversed())
                .skip(offset)
                .limit(safeSize + 1L)
                .map(StoredGrant::grant)
                .toList();
        boolean hasMore = fetched.size() > safeSize;
        List<ConsentGrant> pageItems = hasMore ? fetched.subList(0, safeSize) : fetched;
        return new PagedGrants(List.copyOf(pageItems), hasMore);
    }

    @Override
    public List<ConsentGrant> findFiltered(
            TenantId tenantId,
            String driverRef,
            String hubId,
            int page,
            int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, size);
        String normDriver = (driverRef == null || driverRef.isBlank()) ? null : driverRef.trim();
        String normHub = (hubId == null || hubId.isBlank()) ? null : hubId.trim().toLowerCase(Locale.ROOT);
        long offset = (long) safePage * safeSize;
        return grants.values().stream()
                .filter(entry -> entry.grant().tenantId().equals(tenantId))
                .filter(entry -> normDriver == null || entry.grant().driverRef().equals(normDriver))
                .filter(entry -> normHub == null || entry.grant().hubId().equals(normHub))
                .sorted(Comparator.comparingLong(StoredGrant::createdSequence).reversed())
                .skip(offset)
                .limit(safeSize)
                .map(StoredGrant::grant)
                .toList();
    }

    @Override
    public List<ConsentGrant> findRecentActiveByTenantAndDriver(TenantId tenantId, String driverRef, int maxResults) {
        String normalizedDriver = driverRef.trim();
        int boundedLimit = Math.max(1, maxResults);
        return grants.values().stream()
                .filter(entry -> entry.grant().tenantId().equals(tenantId)
                        && entry.grant().driverRef().equals(normalizedDriver)
                        && entry.grant().status() == GrantStatus.ACTIVE)
                .sorted(Comparator.comparingLong(StoredGrant::createdSequence).reversed())
                .limit(boundedLimit)
                .map(StoredGrant::grant)
                .toList();
    }

    @Override
    public List<ConsentGrant> findByTenantDriverAndHub(TenantId tenantId, String driverRef, String hubId) {
        String normalizedDriver = driverRef.trim();
        String normalizedHub = hubId.trim().toLowerCase(Locale.ROOT);
        return grants.values().stream()
                .filter(entry -> entry.grant().tenantId().equals(tenantId)
                        && entry.grant().driverRef().equals(normalizedDriver)
                        && entry.grant().hubId().equals(normalizedHub))
                .sorted(Comparator.comparingLong(StoredGrant::createdSequence).reversed())
                .map(StoredGrant::grant)
                .toList();
    }

    @Override
    public List<ConsentGrant> findByTenantDriverHubPurpose(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String purposeCode) {
        String normalizedDriver = driverRef.trim();
        String normalizedHub = hubId.trim().toLowerCase(Locale.ROOT);
        String normalizedPurpose = purposeCode.trim().toUpperCase(Locale.ROOT);
        return grants.values().stream()
                .filter(entry -> entry.grant().tenantId().equals(tenantId)
                        && entry.grant().driverRef().equals(normalizedDriver)
                        && entry.grant().hubId().equals(normalizedHub)
                        && entry.grant().purposeCode().equals(normalizedPurpose))
                .sorted(Comparator.comparingLong(StoredGrant::createdSequence).reversed())
                .map(StoredGrant::grant)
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

    @Override
    public GrantRevokedEvent saveRevocationEvent(GrantRevokedEvent event) {
        revocationEvents
                .computeIfAbsent(event.tenantId(), ignored -> new CopyOnWriteArrayList<>())
                .add(event);
        return event;
    }

    @Override
    public List<GrantRevokedEvent> findRevocationEventsByTenant(TenantId tenantId) {
        List<GrantRevokedEvent> events = revocationEvents.get(tenantId);
        return events == null ? List.of() : List.copyOf(events);
    }

    @Override
    public List<GrantRevokedEvent> findRevocationEventsByGrantBounded(
            TenantId tenantId,
            UUID grantId,
            int maxResults) {
        int safeMax = Math.max(1, maxResults);
        List<GrantRevokedEvent> events = revocationEvents.get(tenantId);
        if (events == null) {
            return List.of();
        }
        return events.stream()
                .filter(event -> event.grantId().equals(grantId))
                .limit(safeMax)
                .toList();
    }

    private record TenantGrantKey(TenantId tenantId, UUID grantId) {
    }

    private record TenantIdempotencyKey(TenantId tenantId, String scopedKey) {
    }

    private record StoredGrant(ConsentGrant grant, long createdSequence) {
    }
}
