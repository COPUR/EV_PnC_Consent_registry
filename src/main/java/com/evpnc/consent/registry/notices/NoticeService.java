package com.evpnc.consent.registry.notices;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.ConsentPurpose;
import com.evpnc.consent.registry.shared.CanonicalNoticeHasher;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Service;

/**
 * Manages versioned privacy consent notices, canonical SHA-256 digest calculation and verification,
 * and catalogue pinning (RC-CAT-003).
 */
@Service
public class NoticeService {

    private static final String DEFAULT_LANGUAGE = "tr";

    private final NoticeRepository noticeRepository;
    private final CatalogueService catalogueService;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final ConcurrentMap<String, Object> tenantLocks = new ConcurrentHashMap<>();

    public NoticeService(
            NoticeRepository noticeRepository,
            CatalogueService catalogueService,
            TenantScopeService tenantScopeService,
            Clock clock) {
        this.noticeRepository = Objects.requireNonNull(noticeRepository, "noticeRepository must not be null");
        this.catalogueService = Objects.requireNonNull(catalogueService, "catalogueService must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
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
        String fingerprint = buildPublishFingerprint(
                command.purposeCode(),
                command.noticeVersion(),
                normalizedLanguage,
                canonicalHash);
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

        Object lock = tenantLocks.computeIfAbsent(command.tenantId().value(), ignored -> new Object());
        synchronized (lock) {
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
                    noticeRepository.save(existing.withStatus(NoticeStatus.SUPERSEDED, now));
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
                    now);
            noticeRepository.save(notice);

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
            return new PublishNoticeResult(notice, true);
        }
    }

    public ConsentNotice withdrawNotice(TenantId tenantId, PrincipalContext principal, UUID noticeId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanManageNotices(principal);
        ConsentNotice existing = requireNotice(tenantId, noticeId);
        if (existing.status() == NoticeStatus.WITHDRAWN) {
            return existing;
        }
        return noticeRepository.save(existing.withStatus(NoticeStatus.WITHDRAWN, clock.instant()));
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
            String canonicalHash) {
        return String.join(
                "|",
                purposeCode.trim().toUpperCase(Locale.ROOT),
                noticeVersion.trim(),
                language,
                canonicalHash);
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
            String idempotencyKey) {
    }

    public record PublishNoticeResult(ConsentNotice notice, boolean created) {
    }
}
