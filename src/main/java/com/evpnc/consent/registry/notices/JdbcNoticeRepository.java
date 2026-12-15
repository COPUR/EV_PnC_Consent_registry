package com.evpnc.consent.registry.notices;

import com.evpnc.consent.registry.catalogue.CanonicalCatalogueDefaults;
import com.evpnc.consent.registry.catalogue.ConsentPurpose;
import com.evpnc.consent.registry.persistence.JdbcTimeMapper;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.shared.CanonicalNoticeHasher;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JDBC {@link NoticeRepository} persisting versioned consent notices per tenant schema
 * with canonical v1 baseline fallback.
 */
@Repository
public class JdbcNoticeRepository implements NoticeRepository {

    private static final String DEFAULT_LANGUAGE = "tr";

    private final SpringDataNoticeRepository noticeRepository;
    private final SpringDataNoticeIdempotencyRepository idempotencyRepository;
    private final JdbcAggregateTemplate aggregateTemplate;
    private final TenantSchemaExecutor schemaExecutor;
    private final Map<UUID, ConsentNotice> canonicalNotices;

    public JdbcNoticeRepository(SpringDataNoticeRepository noticeRepository,
            SpringDataNoticeIdempotencyRepository idempotencyRepository,
            JdbcAggregateTemplate aggregateTemplate, TenantSchemaExecutor schemaExecutor) {
        this.noticeRepository = Objects.requireNonNull(noticeRepository, "noticeRepository must not be null");
        this.idempotencyRepository = Objects.requireNonNull(
                idempotencyRepository, "idempotencyRepository must not be null");
        this.aggregateTemplate = Objects.requireNonNull(aggregateTemplate, "aggregateTemplate must not be null");
        this.schemaExecutor = Objects.requireNonNull(schemaExecutor, "schemaExecutor must not be null");
        this.canonicalNotices = buildCanonicalNotices();
    }

    @Override
    public ConsentNotice save(ConsentNotice notice) {
        Objects.requireNonNull(notice, "notice must not be null");
        schemaExecutor.executeInTenantSchemaVoid(notice.tenantId(), () -> {
            Optional<ConsentNoticeEntity> existing = noticeRepository.findById(notice.noticeId());
            long sequence = existing.map(ConsentNoticeEntity::createdSequence)
                    .orElseGet(() -> schemaExecutor.nextSequenceValue("seq_consent_notices_created"));
            ConsentNoticeEntity entity = new ConsentNoticeEntity(notice.noticeId(), notice.purposeCode(),
                    notice.noticeVersion(), notice.language(), notice.title(), notice.content(),
                    notice.contentHash(), notice.status().name(), notice.publishedBy(),
                    JdbcTimeMapper.toOffsetDateTime(notice.publishedAt()),
                    JdbcTimeMapper.toOffsetDateTime(notice.updatedAt()), notice.materialChange(), sequence);
            if (existing.isPresent()) {
                aggregateTemplate.update(entity);
            } else {
                aggregateTemplate.insert(entity);
            }
        });
        return notice;
    }

    @Override
    public Optional<ConsentNotice> findByTenantAndId(TenantId tenantId, UUID noticeId) {
        Optional<ConsentNotice> tenantEntry = schemaExecutor.executeInTenantSchema(tenantId,
                () -> noticeRepository.findById(noticeId).map(entity -> toDomain(tenantId, entity)));
        if (tenantEntry.isPresent()) {
            return tenantEntry;
        }
        ConsentNotice canonical = canonicalNotices.get(noticeId);
        return canonical == null ? Optional.empty() : Optional.of(canonical.forTenant(tenantId));
    }

    @Override
    public List<ConsentNotice> findByTenant(TenantId tenantId) {
        Map<UUID, ConsentNotice> merged = new LinkedHashMap<>();
        List<ConsentNoticeEntity> tenantEntries = schemaExecutor.executeInTenantSchema(
                tenantId, noticeRepository::findAllByOrderByCreatedSequenceDesc);
        for (ConsentNoticeEntity entry : tenantEntries) {
            ConsentNotice notice = toDomain(tenantId, entry);
            merged.put(notice.noticeId(), notice);
        }
        for (ConsentNotice canonical : canonicalNotices.values()) {
            merged.putIfAbsent(canonical.noticeId(), canonical.forTenant(tenantId));
        }
        return List.copyOf(merged.values());
    }

    @Override
    public List<ConsentNotice> findByTenantAndPurpose(TenantId tenantId, String purposeCode) {
        String normalizedPurpose = purposeCode == null ? "" : purposeCode.trim().toUpperCase(Locale.ROOT);
        Map<UUID, ConsentNotice> merged = new LinkedHashMap<>();
        List<ConsentNoticeEntity> tenantEntries = schemaExecutor.executeInTenantSchema(tenantId,
                () -> noticeRepository.findByPurposeCodeOrderByCreatedSequenceDesc(normalizedPurpose));
        for (ConsentNoticeEntity entry : tenantEntries) {
            ConsentNotice notice = toDomain(tenantId, entry);
            merged.put(notice.noticeId(), notice);
        }
        for (ConsentNotice canonical : canonicalNotices.values()) {
            if (canonical.purposeCode().equals(normalizedPurpose)) {
                merged.putIfAbsent(canonical.noticeId(), canonical.forTenant(tenantId));
            }
        }
        return List.copyOf(merged.values());
    }

    @Override
    public Optional<ConsentNotice> findActiveByTenantPurposeAndLanguage(
            TenantId tenantId, String purposeCode, String language) {
        String normalizedPurpose = purposeCode == null ? "" : purposeCode.trim().toUpperCase(Locale.ROOT);
        String normalizedLanguage = (language == null || language.isBlank())
                ? DEFAULT_LANGUAGE : language.trim().toLowerCase(Locale.ROOT);
        return schemaExecutor.executeInTenantSchema(tenantId, () -> {
            Optional<ConsentNoticeEntity> active = noticeRepository
                    .findTopByPurposeCodeAndLanguageAndStatusOrderByCreatedSequenceDesc(
                            normalizedPurpose, normalizedLanguage, NoticeStatus.ACTIVE.name());
            if (active.isPresent()) {
                return active.map(entity -> toDomain(tenantId, entity));
            }
            for (ConsentNotice canonical : canonicalNotices.values()) {
                if (canonical.purposeCode().equals(normalizedPurpose)
                        && canonical.language().equals(normalizedLanguage)
                        && canonical.status() == NoticeStatus.ACTIVE
                        && !noticeRepository.existsById(canonical.noticeId())) {
                    return Optional.of(canonical.forTenant(tenantId));
                }
            }
            return Optional.empty();
        });
    }

    @Override
    public Optional<IdempotencyEntry> findIdempotencyEntry(TenantId tenantId, String scopedKey) {
        return schemaExecutor.executeInTenantSchema(tenantId, () -> idempotencyRepository.findById(scopedKey)
                .map(entity -> new IdempotencyEntry(entity.fingerprint(), entity.noticeId())));
    }

    @Override
    public void saveIdempotencyEntry(TenantId tenantId, String scopedKey, IdempotencyEntry entry) {
        schemaExecutor.executeInTenantSchemaVoid(tenantId, () -> {
            if (!idempotencyRepository.existsById(scopedKey)) {
                aggregateTemplate.insert(
                        new NoticeIdempotencyEntity(scopedKey, entry.fingerprint(), entry.noticeId()));
            }
        });
    }

    private static ConsentNotice toDomain(TenantId tenantId, ConsentNoticeEntity entity) {
        return new ConsentNotice(entity.noticeId(), tenantId, entity.purposeCode(), entity.noticeVersion(),
                entity.language(), entity.title(), entity.content(), entity.contentHash(),
                NoticeStatus.valueOf(entity.status()), entity.publishedBy(),
                JdbcTimeMapper.toInstant(entity.publishedAt()), JdbcTimeMapper.toInstant(entity.updatedAt()),
                entity.materialChange());
    }

    private static Map<UUID, ConsentNotice> buildCanonicalNotices() {
        Map<UUID, ConsentNotice> seeded = new LinkedHashMap<>();
        for (ConsentPurpose purpose : CanonicalCatalogueDefaults.canonicalV1NoticePurposes().values()) {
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
                    CanonicalCatalogueDefaults.CANONICAL_SCOPE,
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
}
