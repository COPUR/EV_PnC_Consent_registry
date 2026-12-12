package com.evpnc.consent.registry.mandate;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC entity for per-vehicle/mandate daily and monthly spend totals. */
@Table("mandate_spend_ledger")
public record MandateSpendLedgerEntity(
        @Id @Column("ledger_key") String ledgerKey, @Column("mandate_id") UUID mandateId,
        @Column("vehicle_id") String vehicleId, @Column("period_key") String periodKey,
        @Column("spent_minor") long spentMinor, @Column("updated_at") OffsetDateTime updatedAt) {
}
