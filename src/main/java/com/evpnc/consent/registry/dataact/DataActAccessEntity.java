package com.evpnc.consent.registry.dataact;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC row for {@code data_act_access_log}. */
@Table("data_act_access_log")
public record DataActAccessEntity(
        @Id @Column("access_id") UUID accessId,
        @Column("share_id") UUID shareId,
        @Column("recipient_id") String recipientId,
        @Column("driver_ref") String driverRef,
        @Column("vehicle_id") String vehicleId,
        @Column("grant_id") UUID grantId,
        @Column("granted_categories_json") String grantedCategoriesJson,
        @Column("traceparent") String traceparent,
        @Column("accessed_at") OffsetDateTime accessedAt,
        @Column("created_sequence") long createdSequence) {
}
