package com.evpnc.consent.registry.dataact;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC row for {@code data_act_idempotency_entries}. */
@Table("data_act_idempotency_entries")
public record DataActIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey,
        @Column("fingerprint") String fingerprint,
        @Column("share_id") UUID shareId,
        @Column("response_json") String responseJson) {
}
