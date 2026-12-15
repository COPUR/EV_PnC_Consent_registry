package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Port for storing and querying tenant-isolated KVKK safeguard records.
 */
public interface SafeguardRepository {

    SafeguardRecord save(SafeguardRecord record);

    Optional<SafeguardRecord> findByTenantAndHub(TenantId tenantId, String hubId);

    List<SafeguardRecord> findByTenant(TenantId tenantId);

    List<SafeguardRecord> findByTenantBounded(TenantId tenantId, int maxRecords);

    List<SafeguardRecord> findAlertCandidates(TenantId tenantId, Instant expiryHorizon, int maxRecords);

    NotifyResult notifyBoardFiling(NotifyCommand command);

    record NotifyCommand(
            TenantId tenantId,
            String hubId,
            Instant notifiedAt,
            String boardNotificationReference,
            Instant updatedAt,
            String idempotencyKey) {
    }

    record NotifyResult(
            SafeguardRecord record,
            boolean newlyNotified) {
    }
}
