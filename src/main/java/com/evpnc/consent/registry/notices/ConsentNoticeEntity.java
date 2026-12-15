package com.evpnc.consent.registry.notices;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped versioned consent notices.
 */
@Table("consent_notices")
public record ConsentNoticeEntity(
        @Id @Column("notice_id") UUID noticeId, @Column("purpose_code") String purposeCode,
        @Column("notice_version") String noticeVersion, @Column("language") String language,
        @Column("title") String title, @Column("content") String content,
        @Column("content_hash") String contentHash, @Column("status") String status,
        @Column("published_by") String publishedBy, @Column("published_at") OffsetDateTime publishedAt,
        @Column("updated_at") OffsetDateTime updatedAt, @Column("material_change") boolean materialChange,
        @Column("created_sequence") long createdSequence) {
}
