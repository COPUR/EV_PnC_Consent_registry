package com.evpnc.consent.registry.catalogue;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Processing purpose and pinned notice hash in the consent catalogue (RC-CAT-002, RC-CAT-003).
 */
public record ConsentPurpose(
        TenantId tenantId,
        String purposeCode,
        String title,
        String description,
        Set<String> dataCategories,
        String defaultLegalBasis,
        String noticeVersion,
        String noticeContentHash,
        boolean active,
        Instant updatedAt) {

    public ConsentPurpose {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (purposeCode == null || purposeCode.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PURPOSE_CODE_MISSING",
                    "purposeCode must not be blank");
        }
        if (title == null || title.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PURPOSE_TITLE_MISSING",
                    "title must not be blank");
        }
        if (dataCategories == null || dataCategories.isEmpty()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "DATA_CATEGORIES_MISSING",
                    "dataCategories must not be empty");
        }
        if (defaultLegalBasis == null || defaultLegalBasis.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "LEGAL_BASIS_MISSING",
                    "defaultLegalBasis must not be blank");
        }
        if (noticeVersion == null || noticeVersion.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_VERSION_MISSING",
                    "noticeVersion must not be blank");
        }
        if (noticeContentHash == null || noticeContentHash.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_HASH_MISSING",
                    "noticeContentHash must not be blank");
        }
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        purposeCode = purposeCode.trim().toUpperCase(Locale.ROOT);
        title = title.trim();
        description = description == null ? "" : description.trim();
        dataCategories = Set.copyOf(dataCategories);
        defaultLegalBasis = defaultLegalBasis.trim();
        noticeVersion = noticeVersion.trim();
        noticeContentHash = noticeContentHash.trim();
    }
}
