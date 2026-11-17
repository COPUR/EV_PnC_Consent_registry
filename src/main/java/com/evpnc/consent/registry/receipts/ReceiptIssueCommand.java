package com.evpnc.consent.registry.receipts;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Input command for issuing a signed consent receipt upon grant activation or revocation.
 */
public record ReceiptIssueCommand(
        UUID grantId,
        TenantId tenantId,
        int version,
        ReceiptStatus status,
        String driverRef,
        String sourceChannel,
        String collectionMethod,
        String language,
        String hubId,
        String hubDisplayName,
        String destinationCountry,
        String purposeCode,
        String purposeTitle,
        String purposeDescription,
        String lawfulBasis,
        String noticeVersion,
        String noticeContentHash,
        Set<String> dataCategories,
        UUID safeguardId,
        String safeguardMechanism,
        String contractReference,
        Instant kvkkNotifiedAt,
        Instant consentTimestamp,
        Instant expiresAt,
        Instant revokedAt) {

    public ReceiptIssueCommand {
        Objects.requireNonNull(grantId, "grantId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(driverRef, "driverRef must not be null");
        Objects.requireNonNull(hubId, "hubId must not be null");
        Objects.requireNonNull(purposeCode, "purposeCode must not be null");
        Objects.requireNonNull(dataCategories, "dataCategories must not be null");
        Objects.requireNonNull(safeguardId, "safeguardId must not be null");
        Objects.requireNonNull(consentTimestamp, "consentTimestamp must not be null");
        dataCategories = Set.copyOf(dataCategories);
    }
}
