package com.evpnc.consent.registry.safeguards;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity tracking idempotent KVKK Board notification requests.
 */
@Table("safeguard_notify_idempotency_entries")
public record SafeguardNotifyIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey,
        @Column("fingerprint") String fingerprint,
        @Column("hub_id") String hubId) {
}
