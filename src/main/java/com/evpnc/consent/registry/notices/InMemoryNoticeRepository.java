package com.evpnc.consent.registry.notices;

import com.evpnc.consent.registry.catalogue.CatalogueRepository;
import com.evpnc.consent.registry.catalogue.ConsentPurpose;
import com.evpnc.consent.registry.catalogue.InMemoryCatalogueRepository;
import com.evpnc.consent.registry.shared.CanonicalNoticeHasher;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.nio.charset.StandardCharsets;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe in-memory {@link NoticeRepository} seeded with default notices aligned to
 * canonical catalogue purposes and isolated per tenant.
 */
@Repository
public class InMemoryNoticeRepository implements NoticeRepository {

    private static final TenantId CANONICAL_SCOPE = TenantId.of("canonical-v1");
    private static final String DEFAULT_LANGUAGE = "tr";

    private final AtomicLong sequenceGenerator = new AtomicLong();
    private final Map<UUID, ConsentNotice> canonicalNotices;
    private final ConcurrentMap<TenantNoticeKey, StoredNotice> tenantNotices = new ConcurrentHashMap<>();
    private final ConcurrentMap<TenantIdempotencyKey, IdempotencyEntry> idempotencyEntries =
            new ConcurrentHashMap<>();

    public InMemoryNoticeRepository() {
        this(new InMemoryCatalogueRepository());
    }

    @Autowired
    public InMemoryNoticeRepository(CatalogueRepository catalogueRepository) {
        Objects.requireNonNull(catalogueRepository, "catalogueRepository must not be null");
        this.canonicalNotices = buildCanonicalNotices(catalogueRepository);
    }

    @Override
    public ConsentNotice save(ConsentNotice notice) {
        Objects.requireNonNull(notice, "notice must not be null");
        TenantNoticeKey key = new TenantNoticeKey(notice.tenantId(), notice.noticeId());
        tenantNotices.compute(key, (ignored, existing) -> {
            long seq = existing != null ? existing.sequence() : sequenceGenerator.incrementAndGet();
            return new StoredNotice(notice, seq);
        });
        return notice;
    }

    @Override
    public Optional<ConsentNotice> findByTenantAndId(TenantId tenantId, UUID noticeId) {
        StoredNotice tenantEntry = tenantNotices.get(new TenantNoticeKey(tenantId, noticeId));
        if (tenantEntry != null) {
            return Optional.of(tenantEntry.notice());
        }
        ConsentNotice canonical = canonicalNotices.get(noticeId);
        return canonical == null ? Optional.empty() : Optional.of(canonical.forTenant(tenantId));
    }

    @Override
    public List<ConsentNotice> findByTenant(TenantId tenantId) {
        Map<UUID, ConsentNotice> merged = new LinkedHashMap<>();
        List<StoredNotice> tenantEntries = tenantNotices.values().stream()
                .filter(entry -> entry.notice().tenantId().equals(tenantId))
                .sorted(Comparator.comparingLong(StoredNotice::sequence).reversed())
                .toList();
        for (StoredNotice entry : tenantEntries) {
            merged.put(entry.notice().noticeId(), entry.notice());
        }
        for (ConsentNotice canonical : canonicalNotices.values()) {
            merged.putIfAbsent(canonical.noticeId(), canonical.forTenant(tenantId));
        }
        return List.copyOf(merged.values());
    }

    @Override
    public List<ConsentNotice> findByTenantAndPurpose(TenantId tenantId, String purposeCode) {
        String normalizedPurpose = purposeCode == null
                ? ""
                : purposeCode.trim().toUpperCase(Locale.ROOT);
        return findByTenant(tenantId).stream()
                .filter(notice -> notice.purposeCode().equals(normalizedPurpose))
                .toList();
    }

    @Override
    public Optional<ConsentNotice> findActiveByTenantPurposeAndLanguage(
            TenantId tenantId,
            String purposeCode,
            String language) {
        String normalizedPurpose = purposeCode == null
                ? ""
                : purposeCode.trim().toUpperCase(Locale.ROOT);
        String normalizedLanguage = (language == null || language.isBlank())
                ? DEFAULT_LANGUAGE
                : language.trim().toLowerCase(Locale.ROOT);
        return findByTenant(tenantId).stream()
                .filter(notice -> notice.purposeCode().equals(normalizedPurpose)
                        && notice.language().equals(normalizedLanguage)
                        && notice.status() == NoticeStatus.ACTIVE)
                .findFirst();
    }

    @Override
    public Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey) {
        return Optional.ofNullable(idempotencyEntries.get(new TenantIdempotencyKey(tenantId, scopedKey)));
    }

    @Override
    public void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry) {
        idempotencyEntries.putIfAbsent(new TenantIdempotencyKey(tenantId, scopedKey), entry);
    }

    private static Map<UUID, ConsentNotice> buildCanonicalNotices(CatalogueRepository catalogueRepository) {
        Map<UUID, ConsentNotice> seeded = new LinkedHashMap<>();
        for (ConsentPurpose purpose : catalogueRepository.findPurposesByTenant(CANONICAL_SCOPE)) {
            UUID noticeId = UUID.nameUUIDFromBytes(
                    ("evpnc:notice:" + purpose.purposeCode() + ":" + purpose.noticeVersion() + ":" + DEFAULT_LANGUAGE)
                            .getBytes(StandardCharsets.UTF_8));
            String content = purpose.description().isBlank() ? purpose.title() : purpose.description();
            String canonicalHash = CanonicalNoticeHasher.computeHash(
                    purpose.purposeCode(),
                    purpose.noticeVersion(),
                    DEFAULT_LANGUAGE,
                    purpose.title(),
                    content);
            seeded.put(noticeId, new ConsentNotice(
                    noticeId,
                    CANONICAL_SCOPE,
                    purpose.purposeCode(),
                    purpose.noticeVersion(),
                    DEFAULT_LANGUAGE,
                    purpose.title(),
                    content,
                    canonicalHash,
                    NoticeStatus.ACTIVE,
                    "system",
                    purpose.updatedAt(),
                    purpose.updatedAt()));
        }
        return Map.copyOf(seeded);
    }

    private record TenantNoticeKey(TenantId tenantId, UUID noticeId) {
    }

    private record TenantIdempotencyKey(TenantId tenantId, String scopedKey) {
    }

    private record StoredNotice(ConsentNotice notice, long sequence) {
    }
}
