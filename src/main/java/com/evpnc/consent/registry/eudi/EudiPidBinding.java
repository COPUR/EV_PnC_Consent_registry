package com.evpnc.consent.registry.eudi;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Immutable pseudonymous EUDI PID identity binding record (ADR-0013; zero raw PII stored). */
public record EudiPidBinding(
        UUID bindingId, TenantId tenantId, String driverRef, String emaid, String pidIssuerId,
        String pidCredentialHash, String holderJwkThumbprint, String assuranceLevel,
        EudiLegalBasis legalBasis, EudiPidBindingStatus status, String rejectionReasonCode,
        UUID mandateId, Instant revokedAt, String revocationReason, Instant createdAt, Instant updatedAt) {

    public EudiPidBinding {
        Objects.requireNonNull(bindingId, "bindingId must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        driverRef = requirePseudonymous(driverRef, 128, "DRIVER_REF_MISSING", "driverRef 1..128 pseudonymous");
        emaid = requirePseudonymous(emaid, 64, "EMAID_MISSING", "emaid 1..64 pseudonymous");
        pidIssuerId = requireBounded(pidIssuerId, 128, "ISSUER_ID_MISSING", "pidIssuerId 1..128");
        pidCredentialHash = requireBounded(
                pidCredentialHash, 128, "CREDENTIAL_HASH_MISSING", "pidCredentialHash 1..128");
        holderJwkThumbprint = requireBounded(
                holderJwkThumbprint, 128, "HOLDER_THUMBPRINT_MISSING", "holderJwkThumbprint 1..128");
        assuranceLevel = requireBounded(assuranceLevel, 32, "ASSURANCE_MISSING", "assuranceLevel 1..32");
        Objects.requireNonNull(legalBasis, "legalBasis must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    public EudiPidBinding revoke(String reason, Instant at) {
        Objects.requireNonNull(at, "at must not be null");
        if (status == EudiPidBindingStatus.REVOKED) {
            return this;
        }
        String cleanReason = (reason == null || reason.isBlank()) ? "driver_revoked_pid" : reason.trim();
        return new EudiPidBinding(bindingId, tenantId, driverRef, emaid, pidIssuerId, pidCredentialHash,
                holderJwkThumbprint, assuranceLevel, legalBasis, EudiPidBindingStatus.REVOKED,
                rejectionReasonCode, mandateId, at, cleanReason, createdAt, at);
    }

    private static String requirePseudonymous(String value, int maxLen, String code, String msg) {
        String trimmed = requireBounded(value, maxLen, code, msg);
        if (trimmed.contains("@")) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "RAW_PII_FORBIDDEN",
                    "Pseudonymous identifier required (email prohibited)");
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
