package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Tenant-scoped KVKK transfer safeguard record for a roaming hub (RC-LEGAL-001..003).
 */
public record SafeguardRecord(
        UUID safeguardId,
        TenantId tenantId,
        String hubId,
        String jurisdictionCountry,
        SafeguardMechanism mechanism,
        String contractReference,
        SafeguardStatus status,
        Instant signedAt,
        Instant kvkkNotifiedAt,
        String boardNotificationReference,
        Instant effectiveFrom,
        Instant expiresAt,
        Instant updatedAt,
        int version) {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    private static final int KVKK_NOTIFICATION_BUSINESS_DAYS = 5;

    public SafeguardRecord {
        Objects.requireNonNull(safeguardId, "safeguardId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (hubId == null || hubId.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "HUB_ID_MISSING", "hubId must not be blank");
        }
        if (jurisdictionCountry == null || jurisdictionCountry.trim().length() != 2) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SAFEGUARD_JURISDICTION_INVALID",
                    "jurisdictionCountry must be a 2-letter ISO country code");
        }
        Objects.requireNonNull(mechanism, "mechanism must not be null");
        if (contractReference == null || contractReference.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SAFEGUARD_CONTRACT_REF_MISSING",
                    "contractReference must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(signedAt, "signedAt must not be null");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (expiresAt != null && !expiresAt.isAfter(effectiveFrom)) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SAFEGUARD_EXPIRY_INVALID",
                    "expiresAt must be after effectiveFrom");
        }
        if (version < 1) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SAFEGUARD_VERSION_INVALID",
                    "version must be >= 1");
        }
        hubId = hubId.trim().toLowerCase(Locale.ROOT);
        jurisdictionCountry = jurisdictionCountry.trim().toUpperCase(Locale.ROOT);
        contractReference = contractReference.trim();
        boardNotificationReference = (boardNotificationReference == null || boardNotificationReference.isBlank())
                ? null
                : boardNotificationReference.trim();
    }

    public SafeguardRecord(
            UUID safeguardId,
            TenantId tenantId,
            String hubId,
            String jurisdictionCountry,
            SafeguardMechanism mechanism,
            String contractReference,
            SafeguardStatus status,
            Instant signedAt,
            Instant kvkkNotifiedAt,
            Instant effectiveFrom,
            Instant expiresAt,
            Instant updatedAt,
            int version) {
        this(safeguardId, tenantId, hubId, jurisdictionCountry, mechanism, contractReference,
                status, signedAt, kvkkNotifiedAt, null, effectiveFrom, expiresAt, updatedAt, version);
    }

    public SafeguardRecord(
            UUID safeguardId,
            TenantId tenantId,
            String hubId,
            String jurisdictionCountry,
            SafeguardMechanism mechanism,
            String contractReference,
            SafeguardStatus status,
            Instant signedAt,
            Instant kvkkNotifiedAt,
            Instant effectiveFrom,
            Instant expiresAt,
            Instant updatedAt) {
        this(safeguardId, tenantId, hubId, jurisdictionCountry, mechanism, contractReference,
                status, signedAt, kvkkNotifiedAt, null, effectiveFrom, expiresAt, updatedAt, 1);
    }

    public Instant notificationDeadline() {
        return notificationDeadline(KVKK_NOTIFICATION_BUSINESS_DAYS);
    }

    public Instant notificationDeadline(int businessDays) {
        return addBusinessDays(signedAt, businessDays);
    }

    public static Instant addBusinessDays(Instant start, int businessDays) {
        Objects.requireNonNull(start, "start must not be null");
        ZonedDateTime cursor = start.atZone(ISTANBUL_ZONE);
        int addedDays = 0;
        while (addedDays < businessDays) {
            cursor = cursor.plusDays(1);
            DayOfWeek day = cursor.getDayOfWeek();
            if (day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY) {
                addedDays++;
            }
        }
        return cursor.toInstant();
    }

    public boolean isNotificationOverdue(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (mechanism != SafeguardMechanism.KVKK_STANDARD_CONTRACT) {
            return false;
        }
        return kvkkNotifiedAt == null && at.isAfter(notificationDeadline());
    }

    public Optional<String> evaluateValidityFailure(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        switch (status) {
            case REVOKED:
                return Optional.of("SAFEGUARD_REVOKED");
            case EXPIRED:
                return Optional.of("SAFEGUARD_EXPIRED");
            case PENDING:
                return Optional.of("SAFEGUARD_PENDING");
            case ACTIVE:
                break;
            default:
                return Optional.of("SAFEGUARD_INACTIVE");
        }
        if (at.isBefore(effectiveFrom)) {
            return Optional.of("SAFEGUARD_NOT_YET_EFFECTIVE");
        }
        if (expiresAt != null && !at.isBefore(expiresAt)) {
            return Optional.of("SAFEGUARD_EXPIRED");
        }
        if (isNotificationOverdue(at)) {
            return Optional.of("SAFEGUARD_NOTIFICATION_OVERDUE");
        }
        return Optional.empty();
    }

    public boolean isValidAt(Instant at) {
        return evaluateValidityFailure(at).isEmpty();
    }

    public SafeguardRecord revoke(Instant revokedAt) {
        Objects.requireNonNull(revokedAt, "revokedAt must not be null");
        return new SafeguardRecord(
                safeguardId,
                tenantId,
                hubId,
                jurisdictionCountry,
                mechanism,
                contractReference,
                SafeguardStatus.REVOKED,
                signedAt,
                kvkkNotifiedAt,
                boardNotificationReference,
                effectiveFrom,
                expiresAt,
                revokedAt,
                version + 1);
    }

    public SafeguardRecord markBoardNotified(
            Instant notifiedAt,
            String boardReference,
            Instant modifiedAt) {
        Objects.requireNonNull(notifiedAt, "notifiedAt must not be null");
        Objects.requireNonNull(modifiedAt, "modifiedAt must not be null");
        if (status == SafeguardStatus.REVOKED) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "SAFEGUARD_REVOKED",
                    "Cannot record KVKK Board notification for a revoked safeguard: " + hubId);
        }
        if (status == SafeguardStatus.EXPIRED || (expiresAt != null && !modifiedAt.isBefore(expiresAt))) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "SAFEGUARD_EXPIRED",
                    "Cannot record KVKK Board notification for an expired safeguard: " + hubId);
        }
        String resolvedRef = (boardReference != null && !boardReference.isBlank())
                ? boardReference.trim()
                : boardNotificationReference;
        return new SafeguardRecord(
                safeguardId,
                tenantId,
                hubId,
                jurisdictionCountry,
                mechanism,
                contractReference,
                status,
                signedAt,
                notifiedAt,
                resolvedRef,
                effectiveFrom,
                expiresAt,
                modifiedAt,
                version + 1);
    }
}
