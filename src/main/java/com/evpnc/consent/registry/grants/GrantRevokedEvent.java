package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Outbox-ready domain event produced immediately upon grant revocation (RC-REV-001, RC-REV-002).
 */
public record GrantRevokedEvent(
        UUID eventId,
        UUID grantId,
        TenantId tenantId,
        int version,
        String driverRef,
        String hubId,
        String purposeCode,
        RevocationReasonCode reasonCode,
        String initiatedBy,
        UUID receiptId,
        Instant revokedAt,
        Instant propagationDeadlineAt,
        String correlationId) {

    private static final Duration PROPAGATION_SLA = Duration.ofMinutes(15);

    public static GrantRevokedEvent fromGrant(
            ConsentGrant revokedGrant,
            String initiatedBy,
            String correlationId) {
        Objects.requireNonNull(revokedGrant, "revokedGrant must not be null");
        Instant revokedAt = Objects.requireNonNull(
                revokedGrant.revokedAt(),
                "revokedAt must be present on revoked grant");
        UUID deterministicId = DeterministicEventId.forGrantChanged(
                revokedGrant.tenantId().value(),
                revokedGrant.grantId(),
                revokedGrant.version(),
                "REVOKED");
        return new GrantRevokedEvent(
                deterministicId,
                revokedGrant.grantId(),
                revokedGrant.tenantId(),
                revokedGrant.version(),
                revokedGrant.driverRef(),
                revokedGrant.hubId(),
                revokedGrant.purposeCode(),
                revokedGrant.revocationReason(),
                initiatedBy,
                revokedGrant.latestReceiptId(),
                revokedAt,
                revokedAt.plus(PROPAGATION_SLA),
                correlationId);
    }
}
