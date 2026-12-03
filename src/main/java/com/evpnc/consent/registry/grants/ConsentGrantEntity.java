package com.evpnc.consent.registry.grants;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped consent grants.
 */
@Table("consent_grants")
public record ConsentGrantEntity(
        @Id @Column("grant_id") UUID grantId,
        @Column("version") int version,
        @Column("driver_ref") String driverRef,
        @Column("hub_id") String hubId,
        @Column("purpose_code") String purposeCode,
        @Column("data_categories_json") String dataCategoriesJson,
        @Column("status") String status,
        @Column("legal_basis") String legalBasis,
        @Column("notice_version") String noticeVersion,
        @Column("notice_content_hash") String noticeContentHash,
        @Column("safeguard_id") UUID safeguardId,
        @Column("safeguard_mechanism") String safeguardMechanism,
        @Column("source") String source,
        @Column("collection_method") String collectionMethod,
        @Column("language") String language,
        @Column("latest_receipt_id") UUID latestReceiptId,
        @Column("granted_at") OffsetDateTime grantedAt,
        @Column("expires_at") OffsetDateTime expiresAt,
        @Column("revoked_at") OffsetDateTime revokedAt,
        @Column("revocation_reason") String revocationReason,
        @Column("revocation_detail") String revocationDetail,
        @Column("revoked_by") String revokedBy,
        @Column("updated_at") OffsetDateTime updatedAt,
        @Column("created_sequence") long createdSequence) {
}
