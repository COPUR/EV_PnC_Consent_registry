package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port for persisting and querying tenant-isolated revocation propagation tasks (RC-REV-002).
 */
public interface PropagationRepository {

    PropagationTask save(PropagationTask task);

    Optional<PropagationTask> findByTenantAndId(TenantId tenantId, UUID taskId);

    Optional<PropagationTask> findByTenantAndGrantVersion(
            TenantId tenantId,
            UUID grantId,
            int grantVersion);

    Optional<PropagationTask> findByTenantAndGrantVersionAndHub(
            TenantId tenantId,
            UUID grantId,
            int grantVersion,
            String hubId);

    Optional<PropagationTask> findBySiblingCorrelation(
            TenantId tenantId,
            String driverRef,
            String purposeCode,
            String hubId,
            String correlationId);

    List<PropagationTask> findByTenant(TenantId tenantId);

    default List<PropagationTask> findDispatchCandidates(TenantId tenantId, String hubId, int limit) {
        int safeLimit = Math.max(1, limit);
        return findByTenant(tenantId).stream()
                .filter(PropagationTask::isActionable)
                .filter(task -> hubId == null || task.hubId().equals(hubId))
                .limit(safeLimit)
                .toList();
    }
}
