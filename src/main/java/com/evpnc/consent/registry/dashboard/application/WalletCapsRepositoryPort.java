package com.evpnc.consent.registry.dashboard.application;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.DriverWalletCapsResponse;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Tenant-isolated persistent port for driver wallet spend caps and composite-keyed idempotency.
 */
public interface WalletCapsRepositoryPort {

    <T> T inWalletCapsLock(TenantId tenantId, Supplier<T> action);

    Optional<DriverWalletCapsResponse> findById(TenantId tenantId, String walletId);

    void seedIfAbsent(TenantId tenantId, DriverWalletCapsResponse profile);

    DriverWalletCapsResponse saveWalletCaps(TenantId tenantId, DriverWalletCapsResponse updated);

    int countByTenant(TenantId tenantId);

    Optional<IdempotentCapRecord> findIdempotency(TenantId tenantId, String walletId, String idempotencyKey);

    void saveIdempotency(TenantId tenantId, String walletId, String idempotencyKey,
            String fingerprint, DriverWalletCapsResponse response);

    record IdempotentCapRecord(String fingerprint, DriverWalletCapsResponse response) {
    }
}
