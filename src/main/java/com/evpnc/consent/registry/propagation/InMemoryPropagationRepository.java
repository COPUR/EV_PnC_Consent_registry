package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe bounded in-memory {@link PropagationRepository} enforcing strict tenant key partitioning
 * and O(1) deduplication indexes.
 */
@Repository
public class InMemoryPropagationRepository implements PropagationRepository {

    private static final int MAX_INDEX_ENTRIES = 50_000;

    private final AtomicLong sequenceGenerator = new AtomicLong();
    private final ConcurrentMap<TenantTaskKey, StoredTask> tasks = new ConcurrentHashMap<>();
    private final Map<GrantVersionHubKey, UUID> grantVersionHubIndex = boundedLruIndex(MAX_INDEX_ENTRIES);
    private final Map<SiblingCorrelationKey, UUID> siblingCorrelationIndex = boundedLruIndex(MAX_INDEX_ENTRIES);

    @Override
    public PropagationTask save(PropagationTask task) {
        Objects.requireNonNull(task, "task must not be null");
        TenantTaskKey key = new TenantTaskKey(task.tenantId(), task.taskId());
        if (tasks.containsKey(key)) {
            tasks.computeIfPresent(key, (ignored, existing) -> new StoredTask(task, existing.sequence()));
            indexSiblingCorrelation(task);
            return task;
        }
        GrantVersionHubKey dedupKey = new GrantVersionHubKey(
                task.tenantId(),
                task.grantId(),
                task.grantVersion(),
                task.hubId());
        UUID existingTaskId = grantVersionHubIndex.putIfAbsent(dedupKey, task.taskId());
        if (existingTaskId != null && !existingTaskId.equals(task.taskId())) {
            StoredTask existing = tasks.get(new TenantTaskKey(task.tenantId(), existingTaskId));
            if (existing != null) {
                return existing.task();
            }
            grantVersionHubIndex.put(dedupKey, task.taskId());
        }
        tasks.compute(key, (ignored, existing) -> {
            long seq = existing != null ? existing.sequence() : sequenceGenerator.incrementAndGet();
            return new StoredTask(task, seq);
        });
        indexSiblingCorrelation(task);
        return task;
    }

    @Override
    public Optional<PropagationTask> findByTenantAndId(TenantId tenantId, UUID taskId) {
        StoredTask entry = tasks.get(new TenantTaskKey(tenantId, taskId));
        return entry == null ? Optional.empty() : Optional.of(entry.task());
    }

    @Override
    public Optional<PropagationTask> findByTenantAndGrantVersion(
            TenantId tenantId,
            UUID grantId,
            int grantVersion) {
        return tasks.values().stream()
                .map(StoredTask::task)
                .filter(task -> task.tenantId().equals(tenantId)
                        && task.grantId().equals(grantId)
                        && task.grantVersion() == grantVersion)
                .findFirst();
    }

    @Override
    public Optional<PropagationTask> findByTenantAndGrantVersionAndHub(
            TenantId tenantId,
            UUID grantId,
            int grantVersion,
            String hubId) {
        String normalizedHub = hubId == null ? "" : hubId.trim().toLowerCase(Locale.ROOT);
        UUID indexedId = grantVersionHubIndex.get(
                new GrantVersionHubKey(tenantId, grantId, grantVersion, normalizedHub));
        if (indexedId != null) {
            return findByTenantAndId(tenantId, indexedId);
        }
        return tasks.values().stream()
                .map(StoredTask::task)
                .filter(task -> task.tenantId().equals(tenantId)
                        && task.grantId().equals(grantId)
                        && task.grantVersion() == grantVersion
                        && task.hubId().equals(normalizedHub))
                .findFirst();
    }

    @Override
    public Optional<PropagationTask> findBySiblingCorrelation(
            TenantId tenantId,
            String driverRef,
            String purposeCode,
            String hubId,
            String correlationId) {
        if (tenantId == null || driverRef == null || purposeCode == null
                || hubId == null || correlationId == null || correlationId.isBlank()) {
            return Optional.empty();
        }
        SiblingCorrelationKey key = siblingKey(tenantId, driverRef, purposeCode, hubId, correlationId);
        UUID indexedId = siblingCorrelationIndex.get(key);
        if (indexedId != null) {
            return findByTenantAndId(tenantId, indexedId);
        }
        return Optional.empty();
    }

    @Override
    public List<PropagationTask> findByTenant(TenantId tenantId) {
        return tasks.values().stream()
                .filter(entry -> entry.task().tenantId().equals(tenantId))
                .sorted(Comparator.comparingLong(StoredTask::sequence))
                .map(StoredTask::task)
                .toList();
    }

    private void indexSiblingCorrelation(PropagationTask task) {
        if (task.correlationId() == null || task.correlationId().isBlank()) {
            return;
        }
        SiblingCorrelationKey key = siblingKey(
                task.tenantId(),
                task.driverRef(),
                task.purposeCode(),
                task.hubId(),
                task.correlationId());
        siblingCorrelationIndex.putIfAbsent(key, task.taskId());
    }

    private static SiblingCorrelationKey siblingKey(
            TenantId tenantId,
            String driverRef,
            String purposeCode,
            String hubId,
            String correlationId) {
        return new SiblingCorrelationKey(
                tenantId,
                driverRef.trim(),
                purposeCode.trim().toUpperCase(Locale.ROOT),
                hubId.trim().toLowerCase(Locale.ROOT),
                correlationId.trim());
    }

    private static <K, V> Map<K, V> boundedLruIndex(int maxEntries) {
        return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxEntries;
            }
        });
    }

    private record TenantTaskKey(TenantId tenantId, UUID taskId) {
    }

    private record GrantVersionHubKey(TenantId tenantId, UUID grantId, int grantVersion, String hubId) {
    }

    private record SiblingCorrelationKey(
            TenantId tenantId,
            String driverRef,
            String purposeCode,
            String hubId,
            String correlationId) {
    }

    private record StoredTask(PropagationTask task, long sequence) {
    }
}
