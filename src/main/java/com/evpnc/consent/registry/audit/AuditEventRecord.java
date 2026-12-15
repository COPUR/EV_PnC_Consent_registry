package com.evpnc.consent.registry.audit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Append-only, hash-chained consent audit record aligned with {@code audit-record.schema.json}
 * (K-09, RC-AUD-001/002).
 */
public record AuditEventRecord(
        String schemaVersion,
        UUID auditRecordId,
        String tenantId,
        long sequenceNumber,
        UUID eventId,
        String eventType,
        String aggregateType,
        String aggregateId,
        String actorType,
        String actorRef,
        String subjectRef,
        Instant occurredAt,
        Instant recordedAt,
        String outcome,
        String payloadDigestSha256,
        String hashAlgorithm,
        String prevHash,
        String recordHash,
        WormAnchor wormAnchor,
        Instant retentionUntil,
        String correlationId) {

    public static final String SCHEMA_VERSION = "1.0.0";
    public static final String HASH_ALGORITHM = "SHA-256";

    /**
     * Daily WORM object-lock anchor metadata attached to an anchored audit record.
     */
    public record WormAnchor(
            LocalDate anchorDate,
            String dailyRootHash,
            String wormObjectUri,
            Instant anchoredAt) {
    }
}
