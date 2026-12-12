package com.evpnc.consent.registry.eudi;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC row for {@code eudi_idempotency_entries}. */
@Table("eudi_idempotency_entries")
public record EudiIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey,
        @Column("fingerprint") String fingerprint,
        @Column("binding_id") UUID bindingId,
        @Column("rejected") boolean rejected,
        @Column("rejection_error_kind") String rejectionErrorKind,
        @Column("rejection_code") String rejectionCode,
        @Column("rejection_message") String rejectionMessage,
        @Column("response_json") String responseJson) {
}
