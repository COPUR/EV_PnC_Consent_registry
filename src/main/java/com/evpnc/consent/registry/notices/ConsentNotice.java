package com.evpnc.consent.registry.notices;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Tenant-scoped versioned consent notice carrying its canonical SHA-256 digest (RC-CAT-003).
 */
public record ConsentNotice(
        UUID noticeId,
        TenantId tenantId,
        String purposeCode,
        String noticeVersion,
        String language,
        String title,
        String content,
        String contentHash,
        NoticeStatus status,
        String publishedBy,
        Instant publishedAt,
        Instant updatedAt,
        boolean materialChange) {

    public ConsentNotice(
            UUID noticeId,
            TenantId tenantId,
            String purposeCode,
            String noticeVersion,
            String language,
            String title,
            String content,
            String contentHash,
            NoticeStatus status,
            String publishedBy,
            Instant publishedAt,
            Instant updatedAt) {
        this(noticeId, tenantId, purposeCode, noticeVersion, language, title, content,
                contentHash, status, publishedBy, publishedAt, updatedAt, false);
    }

    public ConsentNotice {
        Objects.requireNonNull(noticeId, "noticeId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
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
        if (contentHash == null || contentHash.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_HASH_MISSING",
                    "contentHash must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        if (publishedBy == null || publishedBy.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_PUBLISHER_MISSING",
                    "publishedBy must not be blank");
        }
        Objects.requireNonNull(publishedAt, "publishedAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");

        purposeCode = purposeCode.trim().toUpperCase(Locale.ROOT);
        noticeVersion = noticeVersion.trim();
        language = (language == null || language.isBlank())
                ? "tr"
                : language.trim().toLowerCase(Locale.ROOT);
        title = title.trim();
        content = content.trim();
        contentHash = contentHash.trim().toLowerCase(Locale.ROOT);
        publishedBy = publishedBy.trim();
    }

    public ConsentNotice withStatus(NoticeStatus nextStatus, Instant changedAt) {
        Objects.requireNonNull(nextStatus, "nextStatus must not be null");
        Objects.requireNonNull(changedAt, "changedAt must not be null");
        return new ConsentNotice(
                noticeId,
                tenantId,
                purposeCode,
                noticeVersion,
                language,
                title,
                content,
                contentHash,
                nextStatus,
                publishedBy,
                publishedAt,
                changedAt,
                materialChange);
    }

    public ConsentNotice forTenant(TenantId targetTenant) {
        return new ConsentNotice(
                noticeId,
                targetTenant,
                purposeCode,
                noticeVersion,
                language,
                title,
                content,
                contentHash,
                status,
                publishedBy,
                publishedAt,
                updatedAt,
                materialChange);
    }
}
