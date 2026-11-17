package com.evpnc.consent.registry.decision;

import java.time.Instant;
import java.util.UUID;

/**
 * Immutable hash-chained audit record captured for every PDP consent decision.
 */
public record DecisionAuditRecord(
        UUID auditRecordId,
        String tenantId,
        long sequenceNumber,
        UUID decisionId,
        String driverRef,
        String hubId,
        String purposeCode,
        DecisionOutcome outcome,
        DecisionReasonCode reasonCode,
        UUID grantId,
        UUID safeguardId,
        Instant occurredAt,
        String payloadDigestSha256,
        String prevHash,
        String recordHash,
        String correlationId) {
}
