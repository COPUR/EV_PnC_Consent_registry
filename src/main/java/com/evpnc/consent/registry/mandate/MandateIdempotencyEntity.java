package com.evpnc.consent.registry.mandate;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC entity for mandate and MCP tool invocation idempotency entries. */
@Table("mandate_idempotency_entries")
public record MandateIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey, @Column("fingerprint") String fingerprint,
        @Column("mandate_id") UUID mandateId, @Column("response_json") String responseJson) {
}
