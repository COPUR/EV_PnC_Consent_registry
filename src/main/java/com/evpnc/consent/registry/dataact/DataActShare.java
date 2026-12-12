package com.evpnc.consent.registry.dataact;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Immutable EU Data Act third-party vehicle/charging data share aggregate enforcing pseudonymous-only
 * data categories and explicit human driver confirmation (CON-37 / EV-13 / EV-J4).
 */
public record DataActShare(
        UUID shareId, TenantId tenantId, String driverRef, String vehicleId, String recipientId,
        String recipientName, String hubId, String purposeCode, UUID grantId, UUID mandateId,
        Set<String> dataCategories, DataActShareStatus status, boolean humanConfirmed, String confirmedBy,
        Instant confirmedAt, Instant revokedAt, String revocationReason, Instant expiresAt,
        Instant createdAt, Instant updatedAt) {

    public static final Set<String> ALLOWED_DATA_CATEGORIES = Set.of(
            "VEHICLE_TELEMETRY_SUMMARY", "CHARGING_SESSION_DATA", "BATTERY_STATE_OF_CHARGE", "CDR_SUMMARY");

    private static final List<String> RAW_PII_PATTERNS = List.of(
            "VIN", "PLATE", "TCKN", "EMAIL", "PHONE", "NAME", "NATIONAL_ID", "ADDRESS", "PAN");

    public DataActShare {
        Objects.requireNonNull(shareId, "shareId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        driverRef = requirePseudonymous(driverRef, 128, "DRIVER_REF_MISSING", "driverRef 1..128 pseudonymous");
        vehicleId = requirePseudonymous(vehicleId, 128, "VEHICLE_ID_MISSING", "vehicleId 1..128 pseudonymous");
        recipientId = requireBounded(recipientId, 128, "RECIPIENT_ID_MISSING", "recipientId must be 1..128 chars")
                .toLowerCase(Locale.ROOT);
        recipientName = requireBounded(recipientName, 255, "RECIPIENT_NAME_MISSING",
                "recipientName must be 1..255 chars");
        hubId = requireBounded(hubId, 128, "HUB_ID_MISSING", "hubId must be 1..128 chars")
                .toLowerCase(Locale.ROOT);
        purposeCode = requireBounded(purposeCode, 128, "PURPOSE_CODE_MISSING", "purposeCode must be 1..128 chars")
                .toUpperCase(Locale.ROOT);
        Objects.requireNonNull(grantId, "grantId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        dataCategories = validateCategories(dataCategories);
    }

    public static Set<String> validateCategories(Set<String> raw) {
        if (raw == null) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "DATA_CATEGORIES_MISSING",
                    "dataCategories must not be empty");
        }
        Set<String> normalized = new TreeSet<>();
        for (String item : raw) {
            if (item == null || item.isBlank()) {
                continue;
            }
            String token = item.trim().toUpperCase(Locale.ROOT);
            if (RAW_PII_PATTERNS.stream().anyMatch(token::contains)) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "RAW_PII_FORBIDDEN",
                        "Raw PII data category forbidden under ADR-0013: " + token);
            }
            if (!ALLOWED_DATA_CATEGORIES.contains(token)) {
                throw new DomainException(ErrorKind.BAD_REQUEST, "DATA_CATEGORY_NOT_ALLOWED",
                        "Unsupported Data Act category (allow-list only): " + token);
            }
            normalized.add(token);
        }
        if (normalized.isEmpty()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "DATA_CATEGORIES_MISSING",
                    "dataCategories must not be empty");
        }
        return Set.copyOf(normalized);
    }

    public DataActShareStatus effectiveStatusAt(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (status == DataActShareStatus.REVOKED) {
            return DataActShareStatus.REVOKED;
        }
        if (!at.isBefore(expiresAt)) {
            return DataActShareStatus.EXPIRED;
        }
        if (!humanConfirmed || status == DataActShareStatus.PENDING_CONFIRMATION) {
            return DataActShareStatus.PENDING_CONFIRMATION;
        }
        return DataActShareStatus.ACTIVE;
    }

    public boolean isAccessibleAt(Instant at) {
        return effectiveStatusAt(at) == DataActShareStatus.ACTIVE && humanConfirmed;
    }

    public DataActShare confirmByHuman(String driverPrincipal, Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        String actor = requireBounded(driverPrincipal, 128, "PRINCIPAL_MISSING", "driver principal required");
        if (status == DataActShareStatus.REVOKED) {
            throw new DomainException(ErrorKind.CONFLICT, "DATA_ACT_SHARE_REVOKED",
                    "Cannot confirm a revoked share");
        }
        if (!at.isBefore(expiresAt)) {
            throw new DomainException(ErrorKind.CONFLICT, "DATA_ACT_SHARE_EXPIRED",
                    "Cannot confirm an expired share");
        }
        if (humanConfirmed && status == DataActShareStatus.ACTIVE) {
            return this;
        }
        return new DataActShare(shareId, tenantId, driverRef, vehicleId, recipientId, recipientName, hubId,
                purposeCode, grantId, mandateId, dataCategories, DataActShareStatus.ACTIVE, true, actor, at,
                revokedAt, revocationReason, expiresAt, createdAt, at);
    }

    public DataActShare revoke(String reason, Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (status == DataActShareStatus.REVOKED) {
            return this;
        }
        String normalizedReason = (reason == null || reason.isBlank()) ? "driver_revoked_share" : reason.trim();
        return new DataActShare(shareId, tenantId, driverRef, vehicleId, recipientId, recipientName, hubId,
                purposeCode, grantId, mandateId, dataCategories, DataActShareStatus.REVOKED, humanConfirmed,
                confirmedBy, confirmedAt, at, normalizedReason, expiresAt, createdAt, at);
    }

    private static String requirePseudonymous(String value, int maxLen, String code, String msg) {
        String trimmed = requireBounded(value, maxLen, code, msg);
        if (trimmed.contains("@")) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "RAW_PII_FORBIDDEN",
                    "Pseudonymous reference required (email prohibited)");
        }
        return trimmed;
    }

    private static String requireBounded(String value, int maxLen, String code, String msg) {
        if (value == null || value.isBlank() || value.trim().length() > maxLen) {
            throw new DomainException(ErrorKind.BAD_REQUEST, code, msg);
        }
        return value.trim();
    }
}
