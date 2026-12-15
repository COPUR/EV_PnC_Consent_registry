package com.evpnc.consent.registry.audit;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped append-only {@code audit_events}.
 */
@Table("audit_events")
public record AuditEventEntity(
        @Id @Column("audit_record_id") UUID auditRecordId,
        @Column("sequence_number") long sequenceNumber,
        @Column("event_id") UUID eventId,
        @Column("event_type") String eventType,
        @Column("aggregate_type") String aggregateType,
        @Column("aggregate_id") String aggregateId,
        @Column("actor_type") String actorType,
        @Column("actor_ref") String actorRef,
        @Column("subject_ref") String subjectRef,
        @Column("occurred_at") OffsetDateTime occurredAt,
        @Column("recorded_at") OffsetDateTime recordedAt,
        @Column("outcome") String outcome,
        @Column("payload_digest_sha256") String payloadDigestSha256,
        @Column("hash_algorithm") String hashAlgorithm,
        @Column("prev_hash") String prevHash,
        @Column("record_hash") String recordHash,
        @Column("retention_until") OffsetDateTime retentionUntil,
        @Column("correlation_id") String correlationId,
        @Column("worm_anchor_date") LocalDate wormAnchorDate,
        @Column("worm_daily_root_hash") String wormDailyRootHash,
        @Column("worm_object_uri") String wormObjectUri,
        @Column("worm_anchored_at") OffsetDateTime wormAnchoredAt) {
}
