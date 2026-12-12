package com.evpnc.consent.registry.dataact;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC row for {@code data_act_shares}. */
@Table("data_act_shares")
public record DataActShareEntity(
        @Id @Column("share_id") UUID shareId,
        @Column("driver_ref") String driverRef,
        @Column("vehicle_id") String vehicleId,
        @Column("recipient_id") String recipientId,
        @Column("recipient_name") String recipientName,
        @Column("hub_id") String hubId,
        @Column("purpose_code") String purposeCode,
        @Column("grant_id") UUID grantId,
        @Column("mandate_id") UUID mandateId,
        @Column("data_categories_json") String dataCategoriesJson,
        @Column("status") String status,
        @Column("human_confirmed") boolean humanConfirmed,
        @Column("confirmed_by") String confirmedBy,
        @Column("confirmed_at") OffsetDateTime confirmedAt,
        @Column("revoked_at") OffsetDateTime revokedAt,
        @Column("revocation_reason") String revocationReason,
        @Column("expires_at") OffsetDateTime expiresAt,
        @Column("created_at") OffsetDateTime createdAt,
        @Column("updated_at") OffsetDateTime updatedAt,
        @Column("created_sequence") long createdSequence) {
}
