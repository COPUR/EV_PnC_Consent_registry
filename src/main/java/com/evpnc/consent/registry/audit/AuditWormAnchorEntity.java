package com.evpnc.consent.registry.audit;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for daily WORM root-hash anchors in {@code audit_worm_anchors}.
 */
@Table("audit_worm_anchors")
public record AuditWormAnchorEntity(
        @Id @Column("anchor_date") LocalDate anchorDate,
        @Column("anchor_id") UUID anchorId,
        @Column("daily_root_hash") String dailyRootHash,
        @Column("worm_object_uri") String wormObjectUri,
        @Column("anchored_record_count") long anchoredRecordCount,
        @Column("first_sequence_number") long firstSequenceNumber,
        @Column("last_sequence_number") long lastSequenceNumber,
        @Column("anchored_by") String anchoredBy,
        @Column("anchored_at") OffsetDateTime anchoredAt) {
}
