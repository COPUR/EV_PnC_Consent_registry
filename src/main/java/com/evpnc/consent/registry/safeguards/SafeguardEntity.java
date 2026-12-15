package com.evpnc.consent.registry.safeguards;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped KVKK transfer safeguards keyed by roaming hub.
 */
@Table("safeguard_records")
public record SafeguardEntity(
        @Id @Column("hub_id") String hubId,
        @Column("safeguard_id") UUID safeguardId,
        @Column("jurisdiction_country") String jurisdictionCountry,
        @Column("mechanism") String mechanism,
        @Column("contract_reference") String contractReference,
        @Column("status") String status,
        @Column("signed_at") OffsetDateTime signedAt,
        @Column("kvkk_notified_at") OffsetDateTime kvkkNotifiedAt,
        @Column("board_notification_reference") String boardNotificationReference,
        @Column("effective_from") OffsetDateTime effectiveFrom,
        @Column("expires_at") OffsetDateTime expiresAt,
        @Column("updated_at") OffsetDateTime updatedAt,
        @Column("version") int version) {
}
