package com.evpnc.consent.registry.mandate;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC entity for guarded MCP tool audit log entries. */
@Table("mcp_tool_audit_log")
public record McpToolAuditEntity(
        @Id @Column("audit_id") UUID auditId, @Column("mandate_id") UUID mandateId,
        @Column("agent_id") String agentId, @Column("tool_name") String toolName,
        @Column("outcome") String outcome, @Column("reason_code") String reasonCode,
        @Column("consent_id") UUID consentId, @Column("counterparty_id") String counterpartyId,
        @Column("amount_minor") long amountMinor, @Column("dry_run") boolean dryRun,
        @Column("traceparent") String traceparent, @Column("occurred_at") OffsetDateTime occurredAt,
        @Column("created_sequence") long createdSequence) {
}
