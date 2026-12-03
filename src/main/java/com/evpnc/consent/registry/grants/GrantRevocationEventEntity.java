package com.evpnc.consent.registry.grants;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped grant revocation domain events.
 */
@Table("grant_revocation_events")
public record GrantRevocationEventEntity(
        @Id @Column("event_id") UUID eventId,
        @Column("grant_id") UUID grantId,
        @Column("version") int version,
        @Column("driver_ref") String driverRef,
        @Column("hub_id") String hubId,
        @Column("purpose_code") String purposeCode,
        @Column("reason_code") String reasonCode,
        @Column("initiated_by") String initiatedBy,
        @Column("receipt_id") UUID receiptId,
        @Column("revoked_at") OffsetDateTime revokedAt,
        @Column("propagation_deadline_at") OffsetDateTime propagationDeadlineAt,
        @Column("correlation_id") String correlationId,
        @Column("created_sequence") long createdSequence) {
}
