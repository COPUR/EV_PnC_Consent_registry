package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable tenant-isolated roaming hub revocation propagation task enforcing the 15-minute SLA
 * (RC-REV-002).
 */
public record PropagationTask(
        UUID taskId,
        TenantId tenantId,
        UUID grantId,
        UUID revocationEventId,
        int grantVersion,
        String driverRef,
        String hubId,
        String purposeCode,
        String reasonCode,
        PropagationStatus status,
        int attemptCount,
        int maxAttempts,
        Instant createdAt,
        Instant dueAt,
        Instant lastAttemptAt,
        Instant deliveredAt,
        String lastError,
        String hubAckReference,
        String correlationId,
        Instant updatedAt) {

    public static final Duration REVOCATION_SLA = Duration.ofMinutes(15);
    public static final int DEFAULT_MAX_ATTEMPTS = 3;

    public PropagationTask {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(grantId, "grantId must not be null");
        Objects.requireNonNull(revocationEventId, "revocationEventId must not be null");
        if (grantVersion < 2) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "GRANT_VERSION_INVALID",
                    "Revocation grantVersion must be >= 2");
        }
        if (driverRef == null || driverRef.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "DRIVER_REF_MISSING",
                    "driverRef must not be blank");
        }
        if (hubId == null || hubId.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "HUB_ID_MISSING",
                    "hubId must not be blank");
        }
        if (purposeCode == null || purposeCode.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "PURPOSE_CODE_MISSING",
                    "purposeCode must not be blank");
        }
        if (reasonCode == null || reasonCode.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "REASON_CODE_MISSING",
                    "reasonCode must not be blank");
        }
        Objects.requireNonNull(status, "status must not be null");
        if (attemptCount < 0) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "ATTEMPT_COUNT_INVALID",
                    "attemptCount must be >= 0");
        }
        if (maxAttempts < 1) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "MAX_ATTEMPTS_INVALID",
                    "maxAttempts must be >= 1");
        }
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(dueAt, "dueAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");

        driverRef = driverRef.trim();
        hubId = hubId.trim().toLowerCase(Locale.ROOT);
        purposeCode = purposeCode.trim().toUpperCase(Locale.ROOT);
        reasonCode = reasonCode.trim().toUpperCase(Locale.ROOT);
    }

    public boolean isActionable() {
        return status == PropagationStatus.PENDING || status == PropagationStatus.FAILED_RETRYABLE;
    }

    public boolean isSlaBreachedAt(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (deliveredAt != null) {
            return deliveredAt.isAfter(dueAt);
        }
        return at.isAfter(dueAt);
    }

    public PropagationTask markDispatchedSuccess(Instant at, String ackReference) {
        Objects.requireNonNull(at, "at must not be null");
        return new PropagationTask(
                taskId,
                tenantId,
                grantId,
                revocationEventId,
                grantVersion,
                driverRef,
                hubId,
                purposeCode,
                reasonCode,
                PropagationStatus.DELIVERED,
                attemptCount + 1,
                maxAttempts,
                createdAt,
                dueAt,
                at,
                at,
                null,
                ackReference,
                correlationId,
                at);
    }

    public PropagationTask markDispatchFailed(Instant at, String errorDetail) {
        Objects.requireNonNull(at, "at must not be null");
        int nextAttemptCount = attemptCount + 1;
        PropagationStatus nextStatus = nextAttemptCount >= maxAttempts
                ? PropagationStatus.DEAD_LETTER
                : PropagationStatus.FAILED_RETRYABLE;
        String normalizedError = (errorDetail == null || errorDetail.isBlank())
                ? "Hub dispatch failed"
                : errorDetail.trim();
        return new PropagationTask(
                taskId,
                tenantId,
                grantId,
                revocationEventId,
                grantVersion,
                driverRef,
                hubId,
                purposeCode,
                reasonCode,
                nextStatus,
                nextAttemptCount,
                maxAttempts,
                createdAt,
                dueAt,
                at,
                null,
                normalizedError,
                hubAckReference,
                correlationId,
                at);
    }

    public PropagationTask markAcknowledged(Instant at, String ackReference) {
        Objects.requireNonNull(at, "at must not be null");
        return new PropagationTask(
                taskId,
                tenantId,
                grantId,
                revocationEventId,
                grantVersion,
                driverRef,
                hubId,
                purposeCode,
                reasonCode,
                PropagationStatus.DELIVERED,
                attemptCount,
                maxAttempts,
                createdAt,
                dueAt,
                lastAttemptAt,
                at,
                null,
                ackReference,
                correlationId,
                at);
    }
}
