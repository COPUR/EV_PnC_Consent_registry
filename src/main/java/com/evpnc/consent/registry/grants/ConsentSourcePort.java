package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Instant;
import java.util.Set;

/**
 * Domain port isolating registry consent storage from upstream channels (`MOBILE_APP`, `EDEVLET_BRIDGE`).
 */
public interface ConsentSourcePort {

    enum SourceAction {
        GRANT,
        REVOKE
    }

    IngestResult ingest(ConsentSourceCommand command);

    SourceStatus status();

    record ConsentSourceCommand(
            TenantId tenantId,
            PrincipalContext principal,
            String sourceEventId,
            ConsentSource source,
            SourceAction action,
            CollectionMethod collectionMethod,
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> dataCategories,
            String language,
            String noticeVersion,
            String noticeContentHash,
            RevocationReasonCode revocationReason,
            String revocationDetail,
            Instant expiresAt,
            String correlationId) {
    }

    record IngestResult(
            ConsentGrant grant,
            ConsentSource ingestedSource,
            boolean deduplicated,
            boolean mostRestrictiveApplied,
            int affectedGrants) {
    }

    record SourceStatus(
            ConsentSource defaultSource,
            boolean edevletBridgeEnabled,
            boolean failClosedConflict) {
    }
}
