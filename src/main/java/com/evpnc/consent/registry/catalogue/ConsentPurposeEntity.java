package com.evpnc.consent.registry.catalogue;

import java.time.OffsetDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped processing purpose catalogue entries.
 */
@Table("consent_purposes")
public record ConsentPurposeEntity(
        @Id @Column("purpose_code") String purposeCode,
        @Column("title") String title,
        @Column("description") String description,
        @Column("data_categories_json") String dataCategoriesJson,
        @Column("default_legal_basis") String defaultLegalBasis,
        @Column("notice_version") String noticeVersion,
        @Column("notice_content_hash") String noticeContentHash,
        @Column("active") boolean active,
        @Column("updated_at") OffsetDateTime updatedAt) {
}
