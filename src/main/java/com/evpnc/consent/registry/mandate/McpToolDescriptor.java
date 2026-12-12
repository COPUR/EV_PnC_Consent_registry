package com.evpnc.consent.registry.mandate;

/** Read-only catalog metadata describing an ASP-registered guarded MCP tool. */
public record McpToolDescriptor(
        String name,
        String requiredScope,
        boolean requiresConsent,
        boolean mutating,
        boolean supportsDryRun,
        String aspCatalogId) {
}
