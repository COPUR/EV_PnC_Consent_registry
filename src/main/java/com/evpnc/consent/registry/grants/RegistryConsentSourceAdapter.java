package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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
    private final Object[] tenantLockStripes = createStripes(LOCK_STRIPES);

    public RegistryConsentSourceAdapter(
            GrantService grantService,
            GrantRepository grantRepository,
            ConsentSourceProperties properties) {
        this(grantService, grantRepository, properties, (TenantSchemaExecutor) null);
    }

    @Autowired
    public RegistryConsentSourceAdapter(
            GrantService grantService,
            GrantRepository grantRepository,
            ConsentSourceProperties properties,
            ObjectProvider<TenantSchemaExecutor> schemaExecutorProvider) {
        this(grantService, grantRepository, properties,
                schemaExecutorProvider != null ? schemaExecutorProvider.getIfAvailable() : null);
    }

    RegistryConsentSourceAdapter(
            GrantService grantService,
            GrantRepository grantRepository,
            ConsentSourceProperties properties,
            TenantSchemaExecutor schemaExecutor) {
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.grantRepository = Objects.requireNonNull(grantRepository, "grantRepository must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.schemaExecutor = schemaExecutor;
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
        if (command.sourceEventId() == null || command.sourceEventId().isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SOURCE_EVENT_ID_MISSING",
                    "sourceEventId must not be blank");
        }
        if (command.action() == null) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "SOURCE_ACTION_MISSING",
                    "action must be GRANT or REVOKE");
        }
        ConsentSource source = command.source() != null ? command.source() : properties.getDefaultSource();
        assertRoleAuthorizedForSource(command.principal(), source);
        if (source == ConsentSource.EDEVLET_BRIDGE && !properties.isEdevletBridgeEnabled()) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "EDEVLET_BRIDGE_DISABLED",
                    "Optional e-Devlet MCS source is disabled; local app channel remains active");
        }

        return withTenantLock(command, () -> ingestLocked(command, source));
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
            Optional<ConsentGrant> evaluated = grantService.findLatestGrantForEvaluation(
                    command.tenantId(),
                    command.driverRef().trim(),
                    command.hubId().trim().toLowerCase(Locale.ROOT),
                    command.purposeCode().trim().toUpperCase(Locale.ROOT));
            if (evaluated.isPresent()
                    && evaluated.get().status() == GrantStatus.REVOKED
                    && evaluated.get().revocationReason() == RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED) {
                ConsentGrant blocked = evaluated.get();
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

        ConsentGrant primary = null;
        int revokedCount = 0;
        for (ConsentGrant grant : matches) {
            boolean wasActive = grant.status() == GrantStatus.ACTIVE;
            if (wasActive) {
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
        }
        if (primary == null) {
            primary = matches.get(0);
        }
        UUID targetGrantId = primary.grantId();
        grantRepository.saveIdempotencyEntry(
                command.tenantId(),
                sourceKey,
                new GrantRepository.IdempotencyEntry(fingerprint, targetGrantId));
        return new IngestResult(primary, source, false, true, revokedCount);
    }

    private static void assertRoleAuthorizedForSource(PrincipalContext principal, ConsentSource source) {
        if (principal == null) {
            return;
        }
        PrincipalRole role = principal.role();
        if (source == ConsentSource.EDEVLET_BRIDGE
                && role != PrincipalRole.EDEVLET_BRIDGE
                && role != PrincipalRole.EMSP_SERVICE
                && role != PrincipalRole.ADMIN) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "SOURCE_ROLE_FORBIDDEN",
                    "Principal role " + role + " is not permitted to ingest EDEVLET_BRIDGE events");
        }
        if (source == ConsentSource.DPO_CONSOLE
                && role != PrincipalRole.DPO
                && role != PrincipalRole.ADMIN) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "SOURCE_ROLE_FORBIDDEN",
                    "Principal role " + role + " is not permitted to ingest DPO_CONSOLE events");
        }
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
