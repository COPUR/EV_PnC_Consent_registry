package com.evpnc.consent.registry.propagation;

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
 * Thread-safe in-memory {@link PropagationRepository} enforcing strict tenant key partitioning.
 */
@Repository
public class InMemoryPropagationRepository implements PropagationRepository {

    private final AtomicLong sequenceGenerator = new AtomicLong();
    private final ConcurrentMap<TenantTaskKey, StoredTask> tasks = new ConcurrentHashMap<>();

    @Override
    public PropagationTask save(PropagationTask task) {
        Objects.requireNonNull(task, "task must not be null");
        TenantTaskKey key = new TenantTaskKey(task.tenantId(), task.taskId());
        tasks.compute(key, (ignored, existing) -> {
            long seq = existing != null ? existing.sequence() : sequenceGenerator.incrementAndGet();
            return new StoredTask(task, seq);
        });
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
    public List<PropagationTask> findByTenant(TenantId tenantId) {
        return tasks.values().stream()
                .filter(entry -> entry.task().tenantId().equals(tenantId))
                .sorted(Comparator.comparingLong(StoredTask::sequence))
                .map(StoredTask::task)
                .toList();
    }

    private record TenantTaskKey(TenantId tenantId, UUID taskId) {
    }

    private record StoredTask(PropagationTask task, long sequence) {
    }
}
