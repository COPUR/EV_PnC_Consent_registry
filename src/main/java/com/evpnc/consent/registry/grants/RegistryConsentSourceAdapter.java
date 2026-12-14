package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Registry-side implementation of {@link ConsentSourcePort}: defaults to app channel, enforces
 * channel-vs-role authorization, guarantees atomic sourceEventId idempotency prior to grant/receipt
 * mutation, and prevents split-brain writes when upstream fail-closed revocation holds.
 */
@Service
public class RegistryConsentSourceAdapter implements ConsentSourcePort {

    private static final int LOCK_STRIPES = 64;

    private final GrantService grantService;
    private final GrantRepository grantRepository;
    private final ConsentSourceProperties properties;
    private final TenantSchemaExecutor schemaExecutor;
    private final MeterRegistry meterRegistry;
    private final Object[] tenantLockStripes = createStripes(LOCK_STRIPES);

    public RegistryConsentSourceAdapter(
            GrantService grantService,
            GrantRepository grantRepository,
            ConsentSourceProperties properties) {
        this(grantService, grantRepository, properties, (TenantSchemaExecutor) null, (MeterRegistry) null);
    }

    @Autowired
    public RegistryConsentSourceAdapter(
            GrantService grantService,
            GrantRepository grantRepository,
            ConsentSourceProperties properties,
            ObjectProvider<TenantSchemaExecutor> schemaExecutorProvider,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(grantService, grantRepository, properties,
                schemaExecutorProvider != null ? schemaExecutorProvider.getIfAvailable() : null,
                meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null);
    }

    RegistryConsentSourceAdapter(
            GrantService grantService,
            GrantRepository grantRepository,
            ConsentSourceProperties properties,
            TenantSchemaExecutor schemaExecutor,
            MeterRegistry meterRegistry) {
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.grantRepository = Objects.requireNonNull(grantRepository, "grantRepository must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.schemaExecutor = schemaExecutor;
        this.meterRegistry = meterRegistry;
    }

    @Override
    public SourceStatus status() {
        return new SourceStatus(
                properties.getDefaultSource(),
                properties.isEdevletBridgeEnabled(),
                properties.isFailClosedConflict());
    }

    @Override
    public IngestResult ingest(ConsentSourceCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        if (!properties.isEndpointEnabled()) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "CONSENT_SOURCE_ENDPOINT_DISABLED",
                    "ConsentSource endpoint is disabled by kill-switch");
        }
        if (command.sourceEventId() == null || command.sourceEventId().isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SOURCE_EVENT_ID_MISSING",
                    "sourceEventId must not be blank");
        }
        String trimmedEventId = command.sourceEventId().trim();
        if (trimmedEventId.length() > properties.getMaxSourceEventIdLength()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SOURCE_EVENT_ID_TOO_LONG",
                    "sourceEventId exceeds max length of " + properties.getMaxSourceEventIdLength());
        }
        if (command.action() == null) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SOURCE_ACTION_MISSING",
                    "action must be GRANT or REVOKE");
        }
        ConsentSource source = command.source() != null ? command.source() : properties.getDefaultSource();
        GrantService.assertRoleAuthorizedForSource(command.principal(), source);
        if (command.principal() != null) {
            grantService.assertPrincipalCanActFor(command.tenantId(), command.principal(), command.driverRef());
        }
        if (source == ConsentSource.EDEVLET_BRIDGE && !properties.isEdevletBridgeEnabled()) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "EDEVLET_BRIDGE_DISABLED",
                    "Optional e-Devlet MCS source is disabled; local app channel remains active");
        }

        long startNs = System.nanoTime();
        String outcome = "error";
        try {
            IngestResult result = withTenantLock(command, () -> ingestLocked(command, source));
            outcome = result.deduplicated() ? "deduplicated"
                    : (result.mostRestrictiveApplied() ? "most_restrictive" : "applied");
            return result;
        } finally {
            recordIngestMetrics(source, command.action(), outcome, System.nanoTime() - startNs);
        }
    }

    private void recordIngestMetrics(ConsentSource source, SourceAction action, String outcome, long elapsedNs) {
        if (meterRegistry == null) {
            return;
        }
        meterRegistry.counter("evpnc.consent_source.ingest.requests",
                "source", source.name(),
                "action", action.name(),
                "outcome", outcome).increment();
        Timer.builder("evpnc.consent_source.ingest.duration")
                .tag("source", source.name())
                .tag("action", action.name())
                .register(meterRegistry)
                .record(elapsedNs, TimeUnit.NANOSECONDS);
    }

    private IngestResult withTenantLock(ConsentSourceCommand command, Supplier<IngestResult> action) {
        if (schemaExecutor != null) {
            return schemaExecutor.executeInTenantSchemaLocked(command.tenantId(), "consent_source", action);
        }
        Object stripe = tenantLockStripes[Math.floorMod(command.tenantId().value().hashCode(), LOCK_STRIPES)];
        synchronized (stripe) {
            return action.get();
        }
    }

    private IngestResult ingestLocked(ConsentSourceCommand command, ConsentSource source) {
        String sourceKey = "SRC:" + source.name() + ":" + command.sourceEventId().trim();
        String fingerprint = buildFingerprint(command, source);
        Optional<GrantRepository.IdempotencyEntry> existingEntry =
                grantRepository.findIdempotencyEntry(command.tenantId(), sourceKey);
        if (existingEntry.isPresent()) {
            GrantRepository.IdempotencyEntry entry = existingEntry.get();
            if (!entry.fingerprint().equals(fingerprint)) {
                throw new DomainException(
                        ErrorKind.CONFLICT,
                        "SOURCE_EVENT_ID_CONFLICT",
                        "sourceEventId already used with a different ConsentSource payload");
            }
            ConsentGrant existing = grantService.getGrant(command.tenantId(), command.principal(), entry.grantId());
            return new IngestResult(existing, source, true, existing.status() == GrantStatus.REVOKED, 0);
        }

        if (command.action() == SourceAction.GRANT) {
            return applyGrantWithConflictGuard(command, source, sourceKey, fingerprint);
        }
        return applyFailClosedRevoke(command, source, sourceKey, fingerprint);
    }

    private IngestResult applyGrantWithConflictGuard(
            ConsentSourceCommand command,
            ConsentSource source,
            String sourceKey,
            String fingerprint) {
        if (properties.isFailClosedConflict()
                && source != ConsentSource.EDEVLET_BRIDGE
                && command.driverRef() != null && !command.driverRef().isBlank()
                && command.hubId() != null && !command.hubId().isBlank()
                && command.purposeCode() != null && !command.purposeCode().isBlank()) {
            Optional<ConsentGrant> upstreamRevoked = grantService.findActiveUpstreamRevocation(
                    command.tenantId(),
                    command.driverRef().trim(),
                    command.hubId().trim().toLowerCase(Locale.ROOT),
                    command.purposeCode().trim().toUpperCase(Locale.ROOT));
            if (upstreamRevoked.isPresent()) {
                ConsentGrant blocked = upstreamRevoked.get();
                grantRepository.saveIdempotencyEntry(
                        command.tenantId(),
                        sourceKey,
                        new GrantRepository.IdempotencyEntry(fingerprint, blocked.grantId()));
                return new IngestResult(blocked, source, false, true, 0);
            }
        }

        CollectionMethod method = command.collectionMethod() != null
                ? command.collectionMethod()
                : defaultMethodFor(source);
        GrantService.CreateGrantResult created = grantService.createGrant(new GrantService.CreateGrantCommand(
                command.tenantId(),
                command.principal(),
                command.driverRef(),
                command.hubId(),
                command.purposeCode(),
                command.dataCategories(),
                source,
                method,
                command.language(),
                command.noticeVersion(),
                command.noticeContentHash(),
                command.expiresAt(),
                sourceKey));
        grantRepository.saveIdempotencyEntry(
                command.tenantId(),
                sourceKey,
                new GrantRepository.IdempotencyEntry(fingerprint, created.grant().grantId()));
        return new IngestResult(created.grant(), source, false, false, created.created() ? 1 : 0);
    }

    private IngestResult applyFailClosedRevoke(
            ConsentSourceCommand command,
            ConsentSource source,
            String sourceKey,
            String fingerprint) {
        if (command.driverRef() == null || command.driverRef().isBlank()
                || command.hubId() == null || command.hubId().isBlank()
                || command.purposeCode() == null || command.purposeCode().isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "CONSENT_TARGET_MISSING",
                    "driverRef, hubId, and purposeCode are required for REVOKE");
        }
        String driver = command.driverRef().trim();
        String hub = command.hubId().trim().toLowerCase(Locale.ROOT);
        String purpose = command.purposeCode().trim().toUpperCase(Locale.ROOT);
        List<ConsentGrant> matches = grantRepository.findByTenantDriverHubPurpose(
                command.tenantId(), driver, hub, purpose);
        if (matches.isEmpty()) {
            throw new DomainException(
                    ErrorKind.NOT_FOUND,
                    "GRANT_NOT_FOUND",
                    "No consent grant found for target tuple");
        }
        RevocationReasonCode reason = command.revocationReason() != null
                ? command.revocationReason()
                : (source == ConsentSource.EDEVLET_BRIDGE
                        ? RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED
                        : RevocationReasonCode.USER_WITHDREW_CONSENT);
        String detail = (command.revocationDetail() == null || command.revocationDetail().isBlank())
                ? "Revoked via " + source.name() + " event " + command.sourceEventId()
                : command.revocationDetail().trim();

        List<ConsentGrant> activeMatches = matches.stream()
                .filter(grant -> grant.status() == GrantStatus.ACTIVE)
                .limit(properties.getMaxActiveRevokeBatch())
                .toList();
        ConsentGrant primary = null;
        int revokedCount = 0;
        for (ConsentGrant grant : activeMatches) {
            ConsentGrant revoked = grantService.revokeGrant(new GrantService.RevokeGrantCommand(
                    command.tenantId(),
                    command.principal(),
                    grant.grantId(),
                    reason,
                    source.name(),
                    detail,
                    sourceKey + ":" + grant.grantId(),
                    command.correlationId()));
            if (primary == null) {
                primary = revoked;
            }
            if (revoked.status() == GrantStatus.REVOKED) {
                revokedCount++;
            }
        }
        if (primary == null) {
            primary = matches.get(0);
            if (source == ConsentSource.EDEVLET_BRIDGE
                    && grantService.findActiveUpstreamRevocation(command.tenantId(), driver, hub, purpose).isEmpty()) {
                primary = grantService.recordUpstreamRevocationMarker(
                        command.tenantId(),
                        command.principal(),
                        primary,
                        detail,
                        command.correlationId());
            }
        }
        UUID targetGrantId = primary.grantId();
        grantRepository.saveIdempotencyEntry(
                command.tenantId(),
                sourceKey,
                new GrantRepository.IdempotencyEntry(fingerprint, targetGrantId));
        return new IngestResult(primary, source, false, true, revokedCount);
    }

    private static CollectionMethod defaultMethodFor(ConsentSource source) {
        if (source == ConsentSource.EDEVLET_BRIDGE) {
            return CollectionMethod.EDEVLET_CONSENT_BRIDGE;
        }
        if (source == ConsentSource.DPO_CONSOLE) {
            return CollectionMethod.DPO_ASSISTED;
        }
        return CollectionMethod.IN_APP_EXPLICIT;
    }

    private static String buildFingerprint(ConsentSourceCommand command, ConsentSource source) {
        String driver = norm(command.driverRef());
        String hub = norm(command.hubId()).toLowerCase(Locale.ROOT);
        String purpose = norm(command.purposeCode()).toUpperCase(Locale.ROOT);
        String method = command.collectionMethod() == null ? "" : command.collectionMethod().name();
        String reason = command.revocationReason() == null ? "" : command.revocationReason().name();
        String cats = sortedCategories(command.dataCategories());
        String exp = command.expiresAt() == null ? "" : command.expiresAt().toString();
        return String.join("|",
                source.name(),
                command.action().name(),
                driver,
                hub,
                purpose,
                cats,
                method,
                norm(command.language()).toLowerCase(Locale.ROOT),
                norm(command.noticeVersion()),
                norm(command.noticeContentHash()),
                reason,
                norm(command.revocationDetail()),
                exp);
    }

    private static String sortedCategories(java.util.Set<String> categories) {
        if (categories == null || categories.isEmpty()) {
            return "";
        }
        List<String> list = new ArrayList<>();
        for (String cat : categories) {
            if (cat != null && !cat.isBlank()) {
                list.add(cat.trim().toUpperCase(Locale.ROOT));
            }
        }
        Collections.sort(list);
        return String.join(",", list);
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim();
    }

    private static Object[] createStripes(int count) {
        Object[] stripes = new Object[count];
        for (int i = 0; i < count; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }
}
