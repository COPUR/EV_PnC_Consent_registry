package com.evpnc.consent.registry.decision;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped hash-chained PDP decision audit records.
 */
@Table("decision_audit_records")
public record DecisionAuditEntity(
        @Id @Column("audit_record_id") UUID auditRecordId,
        @Column("sequence_number") long sequenceNumber,
        @Column("decision_id") UUID decisionId,
        @Column("driver_ref") String driverRef,
        @Column("hub_id") String hubId,
        @Column("purpose_code") String purposeCode,
        @Column("outcome") String outcome,
        @Column("reason_code") String reasonCode,
        @Column("grant_id") UUID grantId,
        @Column("safeguard_id") UUID safeguardId,
        @Column("occurred_at") OffsetDateTime occurredAt,
        @Column("payload_digest_sha256") String payloadDigestSha256,
        @Column("prev_hash") String prevHash,
        @Column("record_hash") String recordHash,
        @Column("correlation_id") String correlationId) {
}
