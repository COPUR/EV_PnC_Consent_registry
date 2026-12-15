package com.evpnc.consent.registry.audit;

import java.time.LocalDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity storing idempotency keys for daily WORM anchor operations.
 */
@Table("audit_anchor_idempotency_entries")
public record AuditAnchorIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey,
        @Column("fingerprint") String fingerprint,
        @Column("anchor_date") LocalDate anchorDate) {
}
