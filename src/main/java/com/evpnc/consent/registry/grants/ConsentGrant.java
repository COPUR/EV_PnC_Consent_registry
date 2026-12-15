package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Collections;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Immutable tenant-isolated consent grant aggregate linking driver, hub, purpose, and safeguard.
 */
public record ConsentGrant(
        UUID grantId,
        TenantId tenantId,
        int version,
        String driverRef,
        String hubId,
        String purposeCode,
        Set<String> dataCategories,
        GrantStatus status,
        String legalBasis,
        String noticeVersion,
        String noticeContentHash,
        UUID safeguardId,
        SafeguardMechanism safeguardMechanism,
        ConsentSource source,
        CollectionMethod collectionMethod,
        String language,
        UUID latestReceiptId,
        Instant grantedAt,
        Instant expiresAt,
        Instant revokedAt,
        RevocationReasonCode revocationReason,
        String revocationDetail,
        String revokedBy,
        Instant updatedAt) {

    public ConsentGrant {
        Objects.requireNonNull(grantId, "grantId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (version < 1) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "GRANT_VERSION_INVALID", "version must be >= 1");
        }
        if (driverRef == null || driverRef.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "DRIVER_REF_MISSING", "driverRef must not be blank");
        }
        if (hubId == null || hubId.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "HUB_ID_MISSING", "hubId must not be blank");
        }
        if (purposeCode == null || purposeCode.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PURPOSE_CODE_MISSING",
                    "purposeCode must not be blank");
        }
        if (dataCategories == null || dataCategories.isEmpty()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "DATA_CATEGORIES_MISSING",
                    "dataCategories must not be empty");
        }
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(legalBasis, "legalBasis must not be null");
        Objects.requireNonNull(noticeVersion, "noticeVersion must not be null");
        Objects.requireNonNull(noticeContentHash, "noticeContentHash must not be null");
        Objects.requireNonNull(safeguardId, "safeguardId must not be null");
        Objects.requireNonNull(safeguardMechanism, "safeguardMechanism must not be null");
        Objects.requireNonNull(source, "source must not be null");
        Objects.requireNonNull(collectionMethod, "collectionMethod must not be null");
        Objects.requireNonNull(latestReceiptId, "latestReceiptId must not be null");
        Objects.requireNonNull(grantedAt, "grantedAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (expiresAt != null && !expiresAt.isAfter(grantedAt)) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "GRANT_EXPIRY_INVALID",
                    "expiresAt must be after grantedAt");
        }
        driverRef = driverRef.trim();
        hubId = hubId.trim().toLowerCase(Locale.ROOT);
        purposeCode = purposeCode.trim().toUpperCase(Locale.ROOT);
        dataCategories = Collections.unmodifiableSortedSet(new TreeSet<>(dataCategories));
        language = (language == null || language.isBlank()) ? "tr" : language.trim().toLowerCase(Locale.ROOT);
    }

    public boolean isExpiredAt(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        return expiresAt != null && !at.isBefore(expiresAt);
    }

    public GrantStatus effectiveStatusAt(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (status == GrantStatus.REVOKED) {
            return GrantStatus.REVOKED;
        }
        if (isExpiredAt(at)) {
            return GrantStatus.EXPIRED;
        }
        return status;
    }

    public ConsentGrant revoke(
            Instant revokedTimestamp,
            RevocationReasonCode reasonCode,
            String reasonDetail,
            String initiatedBy,
            UUID revocationReceiptId) {
        Objects.requireNonNull(revokedTimestamp, "revokedTimestamp must not be null");
        Objects.requireNonNull(reasonCode, "reasonCode must not be null");
        Objects.requireNonNull(initiatedBy, "initiatedBy must not be null");
        Objects.requireNonNull(revocationReceiptId, "revocationReceiptId must not be null");
        return new ConsentGrant(
                grantId,
                tenantId,
                version + 1,
                driverRef,
                hubId,
                purposeCode,
                dataCategories,
                GrantStatus.REVOKED,
                legalBasis,
                noticeVersion,
                noticeContentHash,
                safeguardId,
                safeguardMechanism,
                source,
                collectionMethod,
                language,
                revocationReceiptId,
                grantedAt,
                expiresAt,
                revokedTimestamp,
                reasonCode,
                reasonDetail,
                initiatedBy,
                revokedTimestamp);
    }

    public ConsentGrant reconfirm(
            String nextNoticeVersion,
            String nextNoticeContentHash,
            ConsentSource nextSource,
            CollectionMethod nextCollectionMethod,
            String nextLanguage,
            UUID nextReceiptId,
            Instant reconfirmedAt) {
        if (nextNoticeVersion == null || nextNoticeVersion.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_VERSION_MISSING",
                    "noticeVersion must not be blank");
        }
        if (nextNoticeContentHash == null || nextNoticeContentHash.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_HASH_MISSING",
                    "noticeContentHash must not be blank");
        }
        Objects.requireNonNull(nextReceiptId, "nextReceiptId must not be null");
        Objects.requireNonNull(reconfirmedAt, "reconfirmedAt must not be null");
        return new ConsentGrant(
                grantId,
                tenantId,
                version + 1,
                driverRef,
                hubId,
                purposeCode,
                dataCategories,
                GrantStatus.ACTIVE,
                legalBasis,
                nextNoticeVersion.trim(),
                nextNoticeContentHash.trim().toLowerCase(Locale.ROOT),
                safeguardId,
                safeguardMechanism,
                nextSource != null ? nextSource : source,
                nextCollectionMethod != null ? nextCollectionMethod : collectionMethod,
                (nextLanguage == null || nextLanguage.isBlank()) ? language : nextLanguage.trim(),
                nextReceiptId,
                grantedAt,
                expiresAt,
                null,
                null,
                null,
                null,
                reconfirmedAt);
    }
}
