package com.evpnc.consent.registry.rights;

import com.evpnc.consent.registry.grants.ConsentGrant;
import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.grants.GrantService;
import com.evpnc.consent.registry.grants.GrantStatus;
import com.evpnc.consent.registry.grants.RevocationReasonCode;
import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Orchestrates KVKK Art. 11 data-subject rights requests and automatically revokes active
 * consent grants upon {@link RightType#ERASURE} or {@link RightType#WITHDRAWAL} resolution.
 */
@Service
public class RightsService {

    private static final String DEFAULT_RIGHTS_REQUEST_CHANGED_TOPIC = "ev.consent.rights-request-changed.v1";

    private final RightsRepository rightsRepository;
    private final GrantService grantService;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final String rightsRequestChangedTopic;
    private final int outboxMaxAttempts;
    private final ConcurrentMap<UUID, Object> requestLocks = new ConcurrentHashMap<>();

    public RightsService(
            RightsRepository rightsRepository,
            GrantService grantService,
            TenantScopeService tenantScopeService,
            Clock clock) {
        this(rightsRepository, grantService, tenantScopeService, clock, Optional.empty(), Optional.empty(),
                DEFAULT_RIGHTS_REQUEST_CHANGED_TOPIC, 0);
    }

    @Autowired
    public RightsService(
            RightsRepository rightsRepository,
            GrantService grantService,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            @Value("${registry.kafka.topics.rights-request-changed:ev.consent.rights-request-changed.v1}")
            String rightsRequestChangedTopic,
            @Value("${registry.outbox.max-attempts:0}") int outboxMaxAttempts) {
        this.rightsRepository = Objects.requireNonNull(rightsRepository, "rightsRepository must not be null");
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.outboxRepository = outboxRepository != null ? outboxRepository.orElse(null) : null;
        this.objectMapper = objectMapper != null ? objectMapper.orElseGet(ObjectMapper::new) : new ObjectMapper();
        this.rightsRequestChangedTopic = (rightsRequestChangedTopic == null || rightsRequestChangedTopic.isBlank())
                ? DEFAULT_RIGHTS_REQUEST_CHANGED_TOPIC : rightsRequestChangedTopic.trim();
        this.outboxMaxAttempts = Math.max(0, outboxMaxAttempts);
    }

    public SubmitRightsRequestResult submitRequest(SubmitRightsRequestCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        tenantScopeService.assertPrincipalMatchesScope(command.tenantId(), command.principal());
        tenantScopeService.assertPrincipalCanActForDriver(command.principal(), command.driverRef());
        if (command.rightType() == null) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "RIGHT_TYPE_MISSING",
                    "rightType must not be null");
        }
        if (command.targetGrantIds() != null && command.targetGrantIds().stream().anyMatch(Objects::isNull)) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "TARGET_GRANT_ID_INVALID",
                    "targetGrantIds must not contain null entries");
        }

        String normalizedKey = normalizeIdempotencyKey(command.idempotencyKey());
        String fingerprint = buildSubmitFingerprint(command);
        if (normalizedKey != null) {
            Optional<RightsRepository.IdempotencyEntry> existingEntry =
                    rightsRepository.findIdempotencyEntry(command.tenantId(), "SUBMIT:" + normalizedKey);
            if (existingEntry.isPresent()) {
                RightsRepository.IdempotencyEntry entry = existingEntry.get();
                if (!entry.fingerprint().equals(fingerprint)) {
                    throw new DomainException(
                            ErrorKind.CONFLICT,
                            "IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key already used with a different rights request payload");
                }
                RightsRequest existing = requireByTenantAndId(command.tenantId(), entry.requestId());
                return new SubmitRightsRequestResult(existing, false);
            }
        }

        Instant now = clock.instant();
        ConsentSource channel = command.channel() != null ? command.channel() : ConsentSource.MOBILE_APP;
        String language = (command.preferredLanguage() == null || command.preferredLanguage().isBlank())
                ? "tr"
                : command.preferredLanguage().trim().toLowerCase(Locale.ROOT);

        RightsRequest created = new RightsRequest(
                UUID.randomUUID(),
                command.tenantId(),
                1,
                command.driverRef().trim(),
                command.rightType(),
                RightsRequestStatus.OPEN,
                command.targetGrantIds(),
                List.of(),
                command.reason(),
                language,
                channel,
                null,
                null,
                now,
                now.plus(RightsRequest.TARGET_SLA),
                now.plus(RightsRequest.LEGAL_SLA),
                null,
                now);
        rightsRepository.save(created);
        if (normalizedKey != null) {
            rightsRepository.saveIdempotencyEntry(
                    command.tenantId(),
                    "SUBMIT:" + normalizedKey,
                    new RightsRepository.IdempotencyEntry(fingerprint, created.requestId()));
        }
        enqueueRightsRequestChanged(created, "RightsRequestSubmitted", null);
        return new SubmitRightsRequestResult(created, true);
    }

    public List<RightsRequest> listRequests(
            TenantId tenantId,
            PrincipalContext principal,
            String driverRef,
            RightType rightType,
            RightsRequestStatus status) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String effectiveDriverRef = driverRef;
        if (principal.role() == PrincipalRole.DRIVER) {
            if (driverRef != null && !driverRef.isBlank()
                    && !principal.principalId().equals(driverRef.trim())) {
                throw new DomainException(
                        ErrorKind.FORBIDDEN,
                        "PRINCIPAL_DRIVER_MISMATCH",
                        "Driver principal may only query its own rights requests");
            }
            effectiveDriverRef = principal.principalId();
        }
        String normalizedDriver = (effectiveDriverRef == null || effectiveDriverRef.isBlank())
                ? null
                : effectiveDriverRef.trim();
        return rightsRepository.findByTenant(tenantId).stream()
                .filter(req -> normalizedDriver == null || req.driverRef().equals(normalizedDriver))
                .filter(req -> rightType == null || req.rightType() == rightType)
                .filter(req -> status == null || req.status() == status)
                .toList();
    }

    public RightsRequest getRequest(TenantId tenantId, PrincipalContext principal, UUID requestId) {
        Objects.requireNonNull(requestId, "requestId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        RightsRequest request = requireByTenantAndId(tenantId, requestId);
        tenantScopeService.assertPrincipalCanActForDriver(principal, request.driverRef());
        return request;
    }

    public RightsRequest resolveRequest(ResolveRightsRequestCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Objects.requireNonNull(command.requestId(), "requestId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(command.tenantId(), command.principal());
        assertCanResolveRequests(command.principal());

        RightsRequestStatus targetStatus = command.targetStatus() != null
                ? command.targetStatus()
                : RightsRequestStatus.RESOLVED;
        if (targetStatus == RightsRequestStatus.OPEN) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "INVALID_STATE_TRANSITION",
                    "Cannot transition rights request back to OPEN");
        }
        String summary = (command.resolutionSummary() == null || command.resolutionSummary().isBlank())
                ? null
                : command.resolutionSummary().trim();
        String normalizedKey = normalizeIdempotencyKey(command.idempotencyKey());
        String fingerprint = command.requestId() + "|" + targetStatus.name() + "|"
                + (summary == null ? "" : summary);

        if (normalizedKey != null) {
            Optional<RightsRepository.IdempotencyEntry> existingEntry =
                    rightsRepository.findIdempotencyEntry(command.tenantId(), "RESOLVE:" + normalizedKey);
            if (existingEntry.isPresent()) {
                RightsRepository.IdempotencyEntry entry = existingEntry.get();
                if (!entry.fingerprint().equals(fingerprint)) {
                    throw new DomainException(
                            ErrorKind.CONFLICT,
                            "IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key already used with a different rights resolution request");
                }
                return requireByTenantAndId(command.tenantId(), entry.requestId());
            }
        }

        Object lock = requestLocks.computeIfAbsent(command.requestId(), ignored -> new Object());
        synchronized (lock) {
            RightsRequest existing = requireByTenantAndId(command.tenantId(), command.requestId());
            if (existing.isClosed()) {
                throw new DomainException(
                        ErrorKind.CONFLICT,
                        "RIGHTS_REQUEST_ALREADY_CLOSED",
                        "Rights request is already closed with status " + existing.status());
            }

            Instant now = clock.instant();
            List<UUID> revokedIds = List.of();
            if (targetStatus == RightsRequestStatus.RESOLVED && existing.requiresAutomaticGrantRevocation()) {
                revokedIds = revokeActiveGrantsForRequest(
                        existing,
                        command.principal(),
                        command.correlationId(),
                        now);
            }

            RightsRequest updated = existing.transition(
                    targetStatus,
                    command.principal().principalId(),
                    summary,
                    revokedIds,
                    now);
            rightsRepository.save(updated);
            if (normalizedKey != null) {
                rightsRepository.saveIdempotencyEntry(
                        command.tenantId(),
                        "RESOLVE:" + normalizedKey,
                        new RightsRepository.IdempotencyEntry(fingerprint, updated.requestId()));
            }
            enqueueRightsRequestChanged(updated, "RightsRequestUpdated", command.correlationId());
            return updated;
        }
    }

    private void enqueueRightsRequestChanged(RightsRequest request, String eventType, String explicitCorrelationId) {
        if (outboxRepository == null) {
            return;
        }
        String tenantValue = request.tenantId().value();
        UUID eventId = DeterministicEventId.forRightsRequestChanged(
                tenantValue, request.requestId(), request.version(), request.status().name());
        String corr = (explicitCorrelationId != null && !explicitCorrelationId.isBlank())
                ? explicitCorrelationId.trim()
                : OutboxSupport.currentRequestCorrelationId(request.requestId().toString());
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "eventId", eventId, "eventType", eventType, "eventVersion", 1,
                "occurredAt", request.updatedAt(), "tenantId", tenantValue,
                "requestId", request.requestId(), "version", request.version(),
                "driverRef", request.driverRef(), "rightType", request.rightType().name(),
                "status", request.status().name(), "targetGrantIds", List.copyOf(request.targetGrantIds()),
                "revokedGrantIds", List.copyOf(request.revokedGrantIds()),
                "handledBy", request.handledBy(), "resolutionSummary", request.resolutionSummary(),
                "targetDueAt", request.targetDueAt(), "legalDueAt", request.legalDueAt(),
                "resolvedAt", request.resolvedAt(), "correlationId", corr, "updatedAt", request.updatedAt());
        String key = tenantValue.toLowerCase(Locale.ROOT) + ":" + request.requestId();
        OutboxSupport.enqueueEvent(outboxRepository, objectMapper, tenantValue,
                OutboxSupport.AGGREGATE_RIGHTS_REQUEST, request.requestId(), request.version(), request.driverRef(),
                eventId, eventType, rightsRequestChangedTopic, key, payload, corr, null,
                outboxMaxAttempts, request.updatedAt());
    }

    private List<UUID> revokeActiveGrantsForRequest(
            RightsRequest request,
            PrincipalContext principal,
            String correlationId,
            Instant now) {
        List<ConsentGrant> driverGrants = grantService.listGrants(
                request.tenantId(),
                principal,
                request.driverRef(),
                null);
        Set<UUID> scopedIds = request.targetGrantIds();
        RevocationReasonCode reasonCode = request.rightType() == RightType.WITHDRAWAL
                ? RevocationReasonCode.USER_WITHDREW_CONSENT
                : RevocationReasonCode.DPO_ORDER;
        String initiatedBy = principal.role() == PrincipalRole.DPO ? "DPO" : "SYSTEM";
        String detail = "Auto-revoked upon resolving " + request.rightType().name()
                + " rights request " + request.requestId();

        List<UUID> revokedIds = new ArrayList<>();
        for (ConsentGrant grant : driverGrants) {
            if (grant.effectiveStatusAt(now) != GrantStatus.ACTIVE) {
                continue;
            }
            if (!scopedIds.isEmpty() && !scopedIds.contains(grant.grantId())) {
                continue;
            }
            ConsentGrant revoked = grantService.revokeGrant(new GrantService.RevokeGrantCommand(
                    request.tenantId(),
                    principal,
                    grant.grantId(),
                    reasonCode,
                    initiatedBy,
                    detail,
                    null,
                    correlationId));
            revokedIds.add(revoked.grantId());
        }
        return List.copyOf(revokedIds);
    }

    private RightsRequest requireByTenantAndId(TenantId tenantId, UUID requestId) {
        return rightsRepository.findByTenantAndId(tenantId, requestId)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.NOT_FOUND,
                        "RIGHTS_REQUEST_NOT_FOUND",
                        "Rights request not found in tenant scope: " + requestId));
    }

    private static void assertCanResolveRequests(PrincipalContext principal) {
        if (principal.role() == PrincipalRole.DRIVER) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "ROLE_NOT_AUTHORIZED",
                    "Driver principals cannot resolve data-subject rights requests");
        }
    }

    private static String normalizeIdempotencyKey(String rawKey) {
        return (rawKey == null || rawKey.isBlank()) ? null : rawKey.trim();
    }

    private static String buildSubmitFingerprint(SubmitRightsRequestCommand command) {
        String driver = command.driverRef() == null ? "" : command.driverRef().trim();
        String type = command.rightType().name();
        String scoped = command.targetGrantIds() == null
                ? ""
                : String.join(",", new TreeSet<>(command.targetGrantIds().stream()
                        .map(UUID::toString)
                        .toList()));
        String reason = command.reason() == null ? "" : command.reason().trim();
        return String.join("|", driver, type, scoped, reason);
    }

    public record SubmitRightsRequestCommand(
            TenantId tenantId,
            PrincipalContext principal,
            String driverRef,
            RightType rightType,
            Set<UUID> targetGrantIds,
            String reason,
            String preferredLanguage,
            ConsentSource channel,
            String idempotencyKey) {
    }

    public record SubmitRightsRequestResult(RightsRequest request, boolean created) {
    }

    public record ResolveRightsRequestCommand(
            TenantId tenantId,
            PrincipalContext principal,
            UUID requestId,
            RightsRequestStatus targetStatus,
            String resolutionSummary,
            String idempotencyKey,
            String correlationId) {
    }
}
