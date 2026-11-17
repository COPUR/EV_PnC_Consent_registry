package com.evpnc.consent.registry.notices;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port for storing and querying tenant-isolated versioned consent notices (RC-CAT-003).
 */
public interface NoticeRepository {

    ConsentNotice save(ConsentNotice notice);

    Optional<ConsentNotice> findByTenantAndId(TenantId tenantId, UUID noticeId);

    List<ConsentNotice> findByTenant(TenantId tenantId);

    List<ConsentNotice> findByTenantAndPurpose(TenantId tenantId, String purposeCode);

    Optional<ConsentNotice> findActiveByTenantPurposeAndLanguage(
            TenantId tenantId,
            String purposeCode,
            String language);

    Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey);

    void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry);

    record IdempotencyEntry(String fingerprint, UUID noticeId) {
    }
}
