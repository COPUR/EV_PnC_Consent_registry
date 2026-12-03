package com.evpnc.consent.registry.receipts;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity storing immutable ISO/IEC TS 27560 consent receipts per tenant schema.
 */
@Table("consent_receipts")
public record ConsentReceiptEntity(
        @Id @Column("receipt_id") UUID receiptId,
        @Column("grant_id") UUID grantId,
        @Column("version") int version,
        @Column("status") String status,
        @Column("issued_at") OffsetDateTime issuedAt,
        @Column("receipt_json") String receiptJson) {
}
