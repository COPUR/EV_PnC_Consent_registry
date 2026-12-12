package com.evpnc.consent.registry.mandate;

import java.time.Instant;
import java.util.UUID;

/** Audit log entry persisted per tenant for every guarded MCP tool invocation (CON-40). */
public record McpToolAuditRecord(
        UUID auditId, UUID mandateId, String agentId, String toolName, McpToolDecisionOutcome outcome,
        String reasonCode, UUID consentId, String counterpartyId, long amountMinor, boolean dryRun,
        String traceparent, Instant occurredAt) {
}
