package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Immutable tenant-isolated roaming hub revocation propagation task enforcing the revocation SLA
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
        Instant updatedAt,
        boolean escalated,
        Instant escalatedAt,
        String escalationReason,
        Instant nextAttemptAt) {

    public static final Duration REVOCATION_SLA = Duration.ofMinutes(15);
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    private static final int MAX_ERROR_LENGTH = 256;
    private static final String REASON_SLA_BREACHED = "REVOCATION_SLA_BREACHED";
    private static final String REASON_MAX_ATTEMPTS = "MAX_ATTEMPTS_EXCEEDED";
    private static final Pattern QUERY_PARAM_PATTERN = Pattern.compile("\\?[^\\s]*");
    private static final Pattern USER_INFO_PATTERN = Pattern.compile("(https?://)[^\\s/@]+@");

    public PropagationTask(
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
        this(
                taskId,
                tenantId,
                grantId,
                revocationEventId,
                grantVersion,
                driverRef,
                hubId,
                purposeCode,
                reasonCode,
                status,
                attemptCount,
                maxAttempts,
                createdAt,
                dueAt,
                lastAttemptAt,
                deliveredAt,
                lastError,
                hubAckReference,
                correlationId,
                updatedAt,
                false,
                null,
                null,
                null);
    }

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
        return (status == PropagationStatus.PENDING
                || status == PropagationStatus.FAILED_RETRYABLE
                || status == PropagationStatus.ESCALATED)
                && attemptCount < maxAttempts;
    }

    public boolean isSlaBreachedAt(Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (escalated && REASON_SLA_BREACHED.equals(escalationReason)) {
            return true;
        }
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
                at,
                escalated,
                escalatedAt,
                escalationReason,
                null);
    }

    public PropagationTask markDispatchFailed(Instant at, String errorDetail) {
        return markDispatchFailed(at, errorDetail, Duration.ZERO);
    }

    public PropagationTask markDispatchFailed(Instant at, String errorDetail, Duration retryBackoff) {
        Objects.requireNonNull(at, "at must not be null");
        Duration effectiveBackoff = (retryBackoff == null || retryBackoff.isNegative())
                ? Duration.ZERO
                : retryBackoff;
        int nextAttemptCount = attemptCount + 1;
        boolean slaBreachedNow = at.isAfter(dueAt) || (escalated && REASON_SLA_BREACHED.equals(escalationReason));
        PropagationStatus nextStatus;
        boolean nextEscalated;
        Instant nextEscalatedAt;
        String nextEscalationReason;
        Instant nextRetryAt;
        if (slaBreachedNow) {
            nextStatus = PropagationStatus.ESCALATED;
            nextEscalated = true;
            nextEscalatedAt = escalatedAt != null ? escalatedAt : at;
            nextEscalationReason = REASON_SLA_BREACHED;
            nextRetryAt = nextAttemptCount < maxAttempts ? at.plus(effectiveBackoff) : null;
        } else if (nextAttemptCount >= maxAttempts) {
            nextStatus = PropagationStatus.DEAD_LETTER;
            nextEscalated = true;
            nextEscalatedAt = escalatedAt != null ? escalatedAt : at;
            nextEscalationReason = REASON_MAX_ATTEMPTS;
            nextRetryAt = null;
        } else {
            nextStatus = PropagationStatus.FAILED_RETRYABLE;
            nextEscalated = false;
            nextEscalatedAt = null;
            nextEscalationReason = null;
            nextRetryAt = at.plus(effectiveBackoff);
        }
        String normalizedError = sanitizeError(errorDetail);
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
                at,
                nextEscalated,
                nextEscalatedAt,
                nextEscalationReason,
                nextRetryAt);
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
                at,
                escalated,
                escalatedAt,
                escalationReason,
                null);
    }

    private static String sanitizeError(String errorDetail) {
        if (errorDetail == null || errorDetail.isBlank()) {
            return "Hub dispatch failed";
        }
        String collapsed = errorDetail.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        String scrubbed = QUERY_PARAM_PATTERN.matcher(collapsed).replaceAll("");
        String sanitized = USER_INFO_PATTERN.matcher(scrubbed).replaceAll("$1");
        if (sanitized.length() <= MAX_ERROR_LENGTH) {
            return sanitized;
        }
        return sanitized.substring(0, MAX_ERROR_LENGTH);
    }
}
