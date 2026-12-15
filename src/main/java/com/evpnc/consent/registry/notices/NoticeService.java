package com.evpnc.consent.registry.notices;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.ConsentPurpose;
import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.shared.CanonicalNoticeHasher;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages versioned privacy consent notices, canonical SHA-256 digest calculation and verification,
 * and catalogue pinning (RC-CAT-003).
 */
@Service
public class NoticeService {

    private static final String DEFAULT_LANGUAGE = "tr";
    private static final String DEFAULT_NOTICE_PUBLISHED_TOPIC = "ev.consent.notice-published.v1";

    private final NoticeRepository noticeRepository;
    private final CatalogueService catalogueService;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final String noticePublishedTopic;
    private final int outboxMaxAttempts;
    private final Counter materialNoticePublishedCounter;
    private final TenantSchemaExecutor schemaExecutor;
    private final ConcurrentMap<String, Object> tenantLocks = new ConcurrentHashMap<>();

    public NoticeService(
            NoticeRepository noticeRepository,
            CatalogueService catalogueService,
            TenantScopeService tenantScopeService,
            Clock clock) {
        this(noticeRepository, catalogueService, tenantScopeService, clock, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), DEFAULT_NOTICE_PUBLISHED_TOPIC, 0);
    }

    public NoticeService(
            NoticeRepository noticeRepository,
            CatalogueService catalogueService,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            String noticePublishedTopic,
            int outboxMaxAttempts) {
        this(noticeRepository, catalogueService, tenantScopeService, clock, outboxRepository, objectMapper,
                Optional.empty(), Optional.empty(), noticePublishedTopic, outboxMaxAttempts);
    }

    @Autowired
    public NoticeService(
            NoticeRepository noticeRepository,
            CatalogueService catalogueService,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<MeterRegistry> meterRegistry,
            Optional<TenantSchemaExecutor> schemaExecutor,
            @Value("${registry.kafka.topics.notice-published:ev.consent.notice-published.v1}")
            String noticePublishedTopic,
            @Value("${registry.outbox.max-attempts:0}") int outboxMaxAttempts) {
        this.noticeRepository = Objects.requireNonNull(noticeRepository, "noticeRepository must not be null");
        this.catalogueService = Objects.requireNonNull(catalogueService, "catalogueService must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.outboxRepository = outboxRepository != null ? outboxRepository.orElse(null) : null;
        this.objectMapper = objectMapper != null ? objectMapper.orElseGet(ObjectMapper::new) : new ObjectMapper();
        this.noticePublishedTopic = (noticePublishedTopic == null || noticePublishedTopic.isBlank())
                ? DEFAULT_NOTICE_PUBLISHED_TOPIC : noticePublishedTopic.trim();
        this.outboxMaxAttempts = Math.max(0, outboxMaxAttempts);
        this.materialNoticePublishedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.rights.notice.material.published").register(meterRegistry.get())
                : null;
        this.schemaExecutor = schemaExecutor != null ? schemaExecutor.orElse(null) : null;
    }

    public String calculateCanonicalHash(
            String purposeCode,
            String noticeVersion,
            String language,
            String title,
            String content) {
        if (purposeCode == null || purposeCode.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PURPOSE_CODE_MISSING",
                    "purposeCode must not be blank");
        }
        if (noticeVersion == null || noticeVersion.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_VERSION_MISSING",
                    "noticeVersion must not be blank");
        }
        if (title == null || title.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_TITLE_MISSING",
                    "title must not be blank");
        }
        if (content == null || content.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_CONTENT_MISSING",
                    "content must not be blank");
        }
        return CanonicalNoticeHasher.computeHash(purposeCode, noticeVersion, language, title, content);
    }

    public boolean verifyNoticeHash(ConsentNotice notice) {
        if (notice == null) {
            return false;
        }
        String canonical = calculateCanonicalHash(
                notice.purposeCode(),
                notice.noticeVersion(),
                notice.language(),
                notice.title(),
                notice.content());
        return canonical.equals(notice.contentHash());
    }

    public boolean verifyNoticeHash(ConsentNotice notice, String expectedContentHash) {
        if (!verifyNoticeHash(notice) || expectedContentHash == null || expectedContentHash.isBlank()) {
            return false;
        }
        return notice.contentHash().equals(expectedContentHash.trim().toLowerCase(Locale.ROOT));
    }

    @Transactional
    public PublishNoticeResult publishNotice(PublishNoticeCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        tenantScopeService.assertPrincipalMatchesScope(command.tenantId(), command.principal());
        assertCanManageNotices(command.principal());

        String normalizedLanguage = (command.language() == null || command.language().isBlank())
                ? DEFAULT_LANGUAGE
                : command.language().trim().toLowerCase(Locale.ROOT);
        String canonicalHash = calculateCanonicalHash(
                command.purposeCode(),
                command.noticeVersion(),
                normalizedLanguage,
                command.title(),
                command.content());

        if (command.expectedContentHash() != null && !command.expectedContentHash().isBlank()) {
            String supplied = command.expectedContentHash().trim().toLowerCase(Locale.ROOT);
            if (!canonicalHash.equals(supplied)) {
                throw new DomainException(
                        ErrorKind.BAD_REQUEST,
                        "NOTICE_HASH_MISMATCH",
                        "Provided contentHash does not match canonical SHA-256 notice digest");
            }
        }

        String normalizedKey = normalizeIdempotencyKey(command.idempotencyKey());
        boolean materialChange = Boolean.TRUE.equals(command.materialChange());
        String fingerprint = buildPublishFingerprint(
                command.purposeCode(),
                command.noticeVersion(),
                normalizedLanguage,
                canonicalHash,
                materialChange);
        if (normalizedKey != null) {
            Optional<NoticeRepository.IdempotencyEntry> existingEntry =
                    noticeRepository.findIdempotencyEntry(command.tenantId(), "PUBLISH:" + normalizedKey);
            if (existingEntry.isPresent()) {
                NoticeRepository.IdempotencyEntry entry = existingEntry.get();
                if (!entry.fingerprint().equals(fingerprint)) {
                    throw new DomainException(
                            ErrorKind.CONFLICT,
                            "IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key already used with a different notice payload");
                }
                ConsentNotice existing = requireNotice(command.tenantId(), entry.noticeId());
                return new PublishNoticeResult(existing, false);
            }
        }

        if (schemaExecutor != null) {
            return schemaExecutor.executeInTenantSchemaLocked(command.tenantId(), "notice_publish", () ->
                    publishNoticeLocked(command, normalizedLanguage, canonicalHash, normalizedKey,
                            fingerprint, materialChange));
        }
        Object lock = tenantLocks.computeIfAbsent(command.tenantId().value(), ignored -> new Object());
        synchronized (lock) {
            return publishNoticeLocked(command, normalizedLanguage, canonicalHash, normalizedKey,
                    fingerprint, materialChange);
        }
    }

    private PublishNoticeResult publishNoticeLocked(
            PublishNoticeCommand command,
            String normalizedLanguage,
            String canonicalHash,
            String normalizedKey,
            String fingerprint,
            boolean materialChange) {
            ConsentPurpose purpose = catalogueService.requireActivePurpose(
                    command.tenantId(),
                    command.purposeCode());
            String normalizedVersion = command.noticeVersion().trim();
            List<ConsentNotice> existingForPurpose = noticeRepository.findByTenantAndPurpose(
                    command.tenantId(),
                    purpose.purposeCode());

            for (ConsentNotice existing : existingForPurpose) {
                if (existing.language().equals(normalizedLanguage)
                        && existing.noticeVersion().equalsIgnoreCase(normalizedVersion)) {
                    throw new DomainException(
                            ErrorKind.CONFLICT,
                            "NOTICE_VERSION_EXISTS",
                            "Notice version already exists for purpose " + purpose.purposeCode()
                                    + " and language " + normalizedLanguage);
                }
            }

            Instant now = clock.instant();
            for (ConsentNotice existing : existingForPurpose) {
                if (existing.language().equals(normalizedLanguage)
                        && existing.status() == NoticeStatus.ACTIVE) {
                    ConsentNotice superseded = noticeRepository.save(
                            existing.withStatus(NoticeStatus.SUPERSEDED, now));
                    enqueueNoticePublished(superseded, "NoticeSuperseded", 2L);
                }
            }

            ConsentNotice notice = new ConsentNotice(
                    UUID.randomUUID(),
                    command.tenantId(),
                    purpose.purposeCode(),
                    normalizedVersion,
                    normalizedLanguage,
                    command.title().trim(),
                    command.content().trim(),
                    canonicalHash,
                    NoticeStatus.ACTIVE,
                    command.principal().principalId(),
                    now,
                    now,
                    materialChange);
            noticeRepository.save(notice);
            if (materialChange && materialNoticePublishedCounter != null) {
                materialNoticePublishedCounter.increment();
            }

            if (DEFAULT_LANGUAGE.equals(normalizedLanguage)) {
                catalogueService.registerPurpose(
                        command.tenantId(),
                        purpose.purposeCode(),
                        purpose.title(),
                        purpose.description(),
                        purpose.dataCategories(),
                        purpose.defaultLegalBasis(),
                        notice.noticeVersion(),
                        notice.contentHash(),
                        purpose.active());
            }

            if (normalizedKey != null) {
                noticeRepository.saveIdempotencyEntry(
                        command.tenantId(),
                        "PUBLISH:" + normalizedKey,
                        new NoticeRepository.IdempotencyEntry(fingerprint, notice.noticeId()));
            }
            enqueueNoticePublished(notice, "NoticePublished", 1L);
            return new PublishNoticeResult(notice, true);
    }

    public ConsentNotice withdrawNotice(TenantId tenantId, PrincipalContext principal, UUID noticeId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanManageNotices(principal);
        ConsentNotice existing = requireNotice(tenantId, noticeId);
        if (existing.status() == NoticeStatus.WITHDRAWN) {
            return existing;
        }
        ConsentNotice saved = noticeRepository.save(existing.withStatus(NoticeStatus.WITHDRAWN, clock.instant()));
        enqueueNoticePublished(saved, "NoticeWithdrawn", 2L);
        return saved;
    }

    private void enqueueNoticePublished(ConsentNotice notice, String eventType, long aggregateVersion) {
        if (outboxRepository == null) {
            return;
        }
        String tenantValue = notice.tenantId().value();
        UUID eventId = DeterministicEventId.forNoticePublished(
                tenantValue, notice.noticeId(), notice.noticeVersion(), notice.status().name());
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "eventId", eventId, "eventType", eventType, "eventVersion", 1,
                "occurredAt", notice.updatedAt(), "tenantId", tenantValue,
                "noticeId", notice.noticeId(), "purposeCode", notice.purposeCode(),
                "noticeVersion", notice.noticeVersion(), "language", notice.language(),
                "title", notice.title(), "contentHash", notice.contentHash(),
                "materialChange", notice.materialChange(),
                "status", notice.status().name(), "publishedBy", notice.publishedBy(),
                "publishedAt", notice.publishedAt(), "updatedAt", notice.updatedAt());
        String key = tenantValue.toLowerCase(Locale.ROOT) + ":" + notice.purposeCode() + ":" + notice.language();
        String corr = OutboxSupport.currentRequestCorrelationId(notice.noticeId().toString());
        OutboxSupport.enqueueEvent(outboxRepository, objectMapper, tenantValue, OutboxSupport.AGGREGATE_CONSENT_NOTICE,
                notice.noticeId(), aggregateVersion, null, eventId, eventType,
                noticePublishedTopic, key, payload, corr, null, outboxMaxAttempts, notice.updatedAt());
    }

    public List<ConsentNotice> listNotices(
            TenantId tenantId,
            PrincipalContext principal,
            String purposeCode,
            String language,
            NoticeStatus status) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String normalizedPurpose = (purposeCode == null || purposeCode.isBlank())
                ? null
                : purposeCode.trim().toUpperCase(Locale.ROOT);
        String normalizedLanguage = (language == null || language.isBlank())
                ? null
                : language.trim().toLowerCase(Locale.ROOT);
        return noticeRepository.findByTenant(tenantId).stream()
                .filter(notice -> normalizedPurpose == null || notice.purposeCode().equals(normalizedPurpose))
                .filter(notice -> normalizedLanguage == null || notice.language().equals(normalizedLanguage))
                .filter(notice -> status == null || notice.status() == status)
                .toList();
    }

    public ConsentNotice getNotice(TenantId tenantId, PrincipalContext principal, UUID noticeId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        return requireNotice(tenantId, noticeId);
    }

    public Optional<ConsentNotice> findActiveNotice(TenantId tenantId, String purposeCode, String language) {
        return noticeRepository.findActiveByTenantPurposeAndLanguage(tenantId, purposeCode, language);
    }

    private ConsentNotice requireNotice(TenantId tenantId, UUID noticeId) {
        Objects.requireNonNull(noticeId, "noticeId must not be null");
        return noticeRepository.findByTenantAndId(tenantId, noticeId)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.NOT_FOUND,
                        "NOTICE_NOT_FOUND",
                        "Consent notice not found in tenant scope: " + noticeId));
    }

    private static void assertCanManageNotices(PrincipalContext principal) {
        if (principal.role() == PrincipalRole.DRIVER) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "ROLE_NOT_AUTHORIZED",
                    "Driver principals cannot publish or withdraw consent notices");
        }
    }

    private static String normalizeIdempotencyKey(String rawKey) {
        return (rawKey == null || rawKey.isBlank()) ? null : rawKey.trim();
    }

    private static String buildPublishFingerprint(
            String purposeCode,
            String noticeVersion,
            String language,
            String canonicalHash,
            boolean materialChange) {
        return String.join(
                "|",
                purposeCode.trim().toUpperCase(Locale.ROOT),
                noticeVersion.trim(),
                language,
                canonicalHash,
                Boolean.toString(materialChange));
    }

    public record PublishNoticeCommand(
            TenantId tenantId,
            PrincipalContext principal,
            String purposeCode,
            String noticeVersion,
            String language,
            String title,
            String content,
            String expectedContentHash,
            String idempotencyKey,
            Boolean materialChange) {

        public PublishNoticeCommand(
                TenantId tenantId,
                PrincipalContext principal,
                String purposeCode,
                String noticeVersion,
                String language,
                String title,
                String content,
                String expectedContentHash,
                String idempotencyKey) {
            this(tenantId, principal, purposeCode, noticeVersion, language, title, content,
                    expectedContentHash, idempotencyKey, false);
        }
    }

    public record PublishNoticeResult(ConsentNotice notice, boolean created) {
    }
}
