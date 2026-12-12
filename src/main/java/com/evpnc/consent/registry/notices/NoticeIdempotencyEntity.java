package com.evpnc.consent.registry.notices;

import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped notice publication idempotency keys.
 */
@Table("notice_idempotency_entries")
public record NoticeIdempotencyEntity(
        @Id @Column("scoped_key") String scopedKey,
        @Column("fingerprint") String fingerprint,
        @Column("notice_id") UUID noticeId) {
}
