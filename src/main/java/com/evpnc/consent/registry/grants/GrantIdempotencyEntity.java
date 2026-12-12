package com.evpnc.consent.registry.grants;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped grant operation idempotency entries.
 */
@Table("grant_idempotency_entries")
public record GrantIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey,
        @Column("fingerprint") String fingerprint,
        @Column("grant_id") UUID grantId) {
}
