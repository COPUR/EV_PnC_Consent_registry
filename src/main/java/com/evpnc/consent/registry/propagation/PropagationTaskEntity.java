package com.evpnc.consent.registry.propagation;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped roaming hub revocation propagation tasks.
 */
@Table("propagation_tasks")
public record PropagationTaskEntity(
        @Id @Column("task_id") UUID taskId, @Column("grant_id") UUID grantId,
        @Column("revocation_event_id") UUID revocationEventId, @Column("grant_version") int grantVersion,
        @Column("driver_ref") String driverRef, @Column("hub_id") String hubId,
        @Column("purpose_code") String purposeCode, @Column("reason_code") String reasonCode,
        @Column("status") String status, @Column("attempt_count") int attemptCount,
        @Column("max_attempts") int maxAttempts, @Column("created_at") OffsetDateTime createdAt,
        @Column("due_at") OffsetDateTime dueAt, @Column("last_attempt_at") OffsetDateTime lastAttemptAt,
        @Column("delivered_at") OffsetDateTime deliveredAt, @Column("last_error") String lastError,
        @Column("hub_ack_reference") String hubAckReference, @Column("correlation_id") String correlationId,
        @Column("updated_at") OffsetDateTime updatedAt, @Column("escalated") boolean escalated,
        @Column("escalated_at") OffsetDateTime escalatedAt, @Column("escalation_reason") String escalationReason,
        @Column("next_attempt_at") OffsetDateTime nextAttemptAt, @Column("created_sequence") long createdSequence) {
}
