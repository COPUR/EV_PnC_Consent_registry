package com.evpnc.consent.registry.mandate;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC entity for tenant-scoped autonomous agent mandates. */
@Table("agent_mandates")
public record AgentMandateEntity(
        @Id @Column("mandate_id") UUID mandateId, @Column("agent_id") String agentId,
        @Column("driver_ref") String driverRef, @Column("vehicle_id") String vehicleId,
        @Column("status") String status, @Column("scopes_json") String scopesJson,
        @Column("per_tx_cap_minor") long perTxCapMinor, @Column("daily_cap_minor") long dailyCapMinor,
        @Column("monthly_cap_minor") long monthlyCapMinor, @Column("currency") String currency,
        @Column("allowed_counterparties_json") String allowedCounterpartiesJson,
        @Column("expires_at") OffsetDateTime expiresAt, @Column("revoked_at") OffsetDateTime revokedAt,
        @Column("revocation_reason") String revocationReason, @Column("created_at") OffsetDateTime createdAt,
        @Column("updated_at") OffsetDateTime updatedAt, @Column("created_sequence") long createdSequence) {
}
