package com.evpnc.consent.registry.rights;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped rights operation idempotency entries.
 */
@Table("rights_idempotency_entries")
public record RightsIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey,
        @Column("fingerprint") String fingerprint,
        @Column("request_id") UUID requestId) {
}
