package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Registry-side implementation of {@link ConsentSourcePort}: defaults to app channel, validates
 * sourceEventId idempotency prior to grant/receipt mutation, and enforces fail-closed revocation.
 */
@Service
public class RegistryConsentSourceAdapter implements ConsentSourcePort {

    private final GrantService grantService;
    private final GrantRepository grantRepository;
    private final ConsentSourceProperties properties;

    public RegistryConsentSourceAdapter(
            GrantService grantService,
            GrantRepository grantRepository,
            ConsentSourceProperties properties) {
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.grantRepository = Objects.requireNonNull(grantRepository, "grantRepository must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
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
        if (source == ConsentSource.EDEVLET_BRIDGE && !properties.isEdevletBridgeEnabled()) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "EDEVLET_BRIDGE_DISABLED",
                    "Optional e-Devlet MCS source is disabled; local app channel remains active");
        }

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
            return new IngestResult(existing, true, existing.status() == GrantStatus.REVOKED, 0);
        }

        if (command.action() == SourceAction.GRANT) {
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
            boolean blockedByUpstream = properties.isFailClosedConflict()
                    && grantService.findLatestGrantForEvaluation(
                            command.tenantId(),
                            created.grant().driverRef(),
                            created.grant().hubId(),
                            created.grant().purposeCode())
                            .map(g -> g.status() == GrantStatus.REVOKED)
                            .orElse(false);
            return new IngestResult(created.grant(), false, blockedByUpstream, created.created() ? 1 : 0);
        }

        return applyFailClosedRevoke(command, source, sourceKey, fingerprint);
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
            if (grant.status() == GrantStatus.ACTIVE || primary == null) {
                ConsentGrant revoked = grantService.revokeGrant(new GrantService.RevokeGrantCommand(
                        command.tenantId(),
                        command.principal(),
                        grant.grantId(),
                        reason,
                        source.name(),
                        detail,
                        sourceKey + ":" + grant.grantId(),
                        command.correlationId()));
                primary = revoked;
                if (revoked.status() == GrantStatus.REVOKED) {
                    revokedCount++;
                }
            }
        }
        UUID targetGrantId = primary.grantId();
        grantRepository.saveIdempotencyEntry(
                command.tenantId(),
                sourceKey,
                new GrantRepository.IdempotencyEntry(fingerprint, targetGrantId));
        return new IngestResult(primary, false, true, revokedCount);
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
        String driver = command.driverRef() == null ? "" : command.driverRef().trim();
        String hub = command.hubId() == null ? "" : command.hubId().trim().toLowerCase(Locale.ROOT);
        String purpose = command.purposeCode() == null ? "" : command.purposeCode().trim().toUpperCase(Locale.ROOT);
        String reason = command.revocationReason() == null ? "" : command.revocationReason().name();
        return source.name() + "|" + command.action().name() + "|" + driver + "|" + hub + "|" + purpose
                + "|" + reason + "|" + (clockSafe(command));
    }

    private static String clockSafe(ConsentSourceCommand command) {
        return command.expiresAt() == null ? "" : command.expiresAt().toString();
    }
}
