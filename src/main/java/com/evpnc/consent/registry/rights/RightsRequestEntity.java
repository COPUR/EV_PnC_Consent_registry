package com.evpnc.consent.registry.rights;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped KVKK Art. 11 data-subject rights requests.
 */
@Table("rights_requests")
public record RightsRequestEntity(
        @Id @Column("request_id") UUID requestId,
        @Column("version") int version,
        @Column("driver_ref") String driverRef,
        @Column("right_type") String rightType,
        @Column("status") String status,
        @Column("target_grant_ids_json") String targetGrantIdsJson,
        @Column("revoked_grant_ids_json") String revokedGrantIdsJson,
        @Column("reason") String reason,
        @Column("preferred_language") String preferredLanguage,
        @Column("channel") String channel,
        @Column("handled_by") String handledBy,
        @Column("resolution_summary") String resolutionSummary,
        @Column("submitted_at") OffsetDateTime submittedAt,
        @Column("target_due_at") OffsetDateTime targetDueAt,
        @Column("legal_due_at") OffsetDateTime legalDueAt,
        @Column("resolved_at") OffsetDateTime resolvedAt,
        @Column("updated_at") OffsetDateTime updatedAt,
        @Column("created_sequence") long createdSequence) {
}
