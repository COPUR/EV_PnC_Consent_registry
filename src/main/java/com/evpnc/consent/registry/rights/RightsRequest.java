package com.evpnc.consent.registry.rights;

import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Tenant-isolated KVKK Art. 11 data-subject rights request aggregate with SLA tracking
 * (RC-RIGHTS-001..003).
 */
public record RightsRequest(
        UUID requestId,
        TenantId tenantId,
        int version,
        String driverRef,
        RightType rightType,
        RightsRequestStatus status,
        Set<UUID> targetGrantIds,
        List<UUID> revokedGrantIds,
        String reason,
        String preferredLanguage,
        ConsentSource channel,
        String handledBy,
        String resolutionSummary,
        Instant submittedAt,
        Instant targetDueAt,
        Instant legalDueAt,
        Instant resolvedAt,
        Instant updatedAt) {

    public static final Duration TARGET_SLA = Duration.ofDays(7);
    public static final Duration LEGAL_SLA = Duration.ofDays(30);

    public RightsRequest {
        Objects.requireNonNull(requestId, "requestId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (version < 1) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "RIGHTS_REQUEST_VERSION_INVALID",
                    "version must be >= 1");
        }
        if (driverRef == null || driverRef.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "DRIVER_REF_MISSING",
                    "driverRef must not be blank");
        }
        Objects.requireNonNull(rightType, "rightType must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(channel, "channel must not be null");
        Objects.requireNonNull(submittedAt, "submittedAt must not be null");
        Objects.requireNonNull(targetDueAt, "targetDueAt must not be null");
        Objects.requireNonNull(legalDueAt, "legalDueAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");

        driverRef = driverRef.trim();
        if (targetGrantIds != null && targetGrantIds.stream().anyMatch(Objects::isNull)) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "TARGET_GRANT_ID_INVALID",
                    "targetGrantIds must not contain null entries");
        }
        targetGrantIds = targetGrantIds == null ? Set.of() : Set.copyOf(targetGrantIds);
        revokedGrantIds = revokedGrantIds == null ? List.of() : List.copyOf(revokedGrantIds);
        reason = reason == null ? null : reason.trim();
        preferredLanguage = (preferredLanguage == null || preferredLanguage.isBlank())
                ? "tr"
                : preferredLanguage.trim().toLowerCase(Locale.ROOT);
        handledBy = handledBy == null ? null : handledBy.trim();
        resolutionSummary = resolutionSummary == null ? null : resolutionSummary.trim();
    }

    public boolean isClosed() {
        return status == RightsRequestStatus.RESOLVED || status == RightsRequestStatus.REJECTED;
    }

    public boolean requiresAutomaticGrantRevocation() {
        return rightType == RightType.ERASURE || rightType == RightType.WITHDRAWAL;
    }

    public RightsRequest transition(
            RightsRequestStatus nextStatus,
            String handlerRef,
            String summary,
            List<UUID> newlyRevokedGrantIds,
            Instant changedAt) {
        Objects.requireNonNull(nextStatus, "nextStatus must not be null");
        Objects.requireNonNull(changedAt, "changedAt must not be null");
        Instant nextResolvedAt = (nextStatus == RightsRequestStatus.RESOLVED
                || nextStatus == RightsRequestStatus.REJECTED)
                ? changedAt
                : null;
        return new RightsRequest(
                requestId,
                tenantId,
                version + 1,
                driverRef,
                rightType,
                nextStatus,
                targetGrantIds,
                newlyRevokedGrantIds != null ? newlyRevokedGrantIds : revokedGrantIds,
                reason,
                preferredLanguage,
                channel,
                handlerRef,
                summary,
                submittedAt,
                targetDueAt,
                legalDueAt,
                nextResolvedAt,
                changedAt);
    }
}
