package com.evpnc.consent.registry.rights;

import com.evpnc.consent.registry.audit.AuditTrailService;
import com.evpnc.consent.registry.dataact.DataActShareService;
import com.evpnc.consent.registry.dataact.DataActShareStatus;
import com.evpnc.consent.registry.eudi.EudiIdentityService;
import com.evpnc.consent.registry.eudi.EudiPidBindingStatus;
import com.evpnc.consent.registry.grants.ConsentGrant;
import com.evpnc.consent.registry.grants.ConsentSource;
import com.evpnc.consent.registry.grants.GrantRepository;
import com.evpnc.consent.registry.grants.GrantService;
import com.evpnc.consent.registry.grants.GrantStatus;
import com.evpnc.consent.registry.grants.RevocationReasonCode;
import com.evpnc.consent.registry.mandate.MandateAndMcpService;
import com.evpnc.consent.registry.mandate.MandateStatus;
import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.receipts.ConsentReceipt;
import com.evpnc.consent.registry.receipts.ReceiptService;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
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
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Predicate;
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
    public static final String METRIC_CASCADE_REVOKED = "evpnc.registry.rights.cascade.revoked";
    private static final int MAX_CASCADE_PAGES = 100;

    private final RightsRepository rightsRepository;
    private final GrantService grantService;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final GrantRepository grantRepository;
    private final ReceiptService receiptService;
    private final AuditTrailService auditTrailService;
    private final DataActShareService dataActShareService;
    private final MandateAndMcpService mandateAndMcpService;
    private final EudiIdentityService eudiIdentityService;
    private final String rightsRequestChangedTopic;
    private final int outboxMaxAttempts;
    private final int maxListWindow;
    private final int maxExportGrants;
    private final boolean cascadeRevocationEnabled;
    private final Counter exportGeneratedCounter;
    private final Counter cascadeRevokedCounter;
    private final ConcurrentMap<UUID, Object> requestLocks = new ConcurrentHashMap<>();

    public RightsService(
            RightsRepository rightsRepository,
            GrantService grantService,
            TenantScopeService tenantScopeService,
            Clock clock) {
        this(rightsRepository, grantService, tenantScopeService, clock, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                DEFAULT_RIGHTS_REQUEST_CHANGED_TOPIC, 0, 200, 100);
    }

    public RightsService(
            RightsRepository rightsRepository,
            GrantService grantService,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            String rightsRequestChangedTopic,
            int outboxMaxAttempts) {
        this(rightsRepository, grantService, tenantScopeService, clock, outboxRepository, objectMapper,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                rightsRequestChangedTopic, outboxMaxAttempts, 200, 100);
    }

    public RightsService(
            RightsRepository rightsRepository,
            GrantService grantService,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<GrantRepository> grantRepository,
            Optional<ReceiptService> receiptService,
            Optional<MeterRegistry> meterRegistry,
            Optional<AuditTrailService> auditTrailService,
            String rightsRequestChangedTopic,
            int outboxMaxAttempts,
            int maxListWindow,
            int maxExportGrants) {
        this(rightsRepository, grantService, tenantScopeService, clock, outboxRepository, objectMapper,
                grantRepository, receiptService, meterRegistry, auditTrailService,
                Optional.empty(), Optional.empty(), Optional.empty(),
                rightsRequestChangedTopic, outboxMaxAttempts, maxListWindow, maxExportGrants, true);
    }

    @Autowired
    public RightsService(
            RightsRepository rightsRepository,
            GrantService grantService,
            TenantScopeService tenantScopeService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<GrantRepository> grantRepository,
            Optional<ReceiptService> receiptService,
            Optional<MeterRegistry> meterRegistry,
            Optional<AuditTrailService> auditTrailService,
            Optional<DataActShareService> dataActShareService,
            Optional<MandateAndMcpService> mandateAndMcpService,
            Optional<EudiIdentityService> eudiIdentityService,
            @Value("${registry.kafka.topics.rights-request-changed:ev.consent.rights-request-changed.v1}")
            String rightsRequestChangedTopic,
            @Value("${registry.outbox.max-attempts:0}") int outboxMaxAttempts,
            @Value("${registry.rights.max-list-window:200}") int maxListWindow,
            @Value("${registry.rights.max-export-grants:100}") int maxExportGrants,
            @Value("${registry.rights.cascade-revocation-enabled:true}") boolean cascadeRevocationEnabled) {
        this.rightsRepository = Objects.requireNonNull(rightsRepository, "rightsRepository must not be null");
        this.grantService = Objects.requireNonNull(grantService, "grantService must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.outboxRepository = outboxRepository != null ? outboxRepository.orElse(null) : null;
        this.objectMapper = objectMapper != null ? objectMapper.orElseGet(ObjectMapper::new) : new ObjectMapper();
        this.grantRepository = grantRepository != null ? grantRepository.orElse(null) : null;
        this.receiptService = receiptService != null ? receiptService.orElse(null) : null;
        this.auditTrailService = auditTrailService != null ? auditTrailService.orElse(null) : null;
        this.dataActShareService = dataActShareService != null ? dataActShareService.orElse(null) : null;
        this.mandateAndMcpService = mandateAndMcpService != null ? mandateAndMcpService.orElse(null) : null;
        this.eudiIdentityService = eudiIdentityService != null ? eudiIdentityService.orElse(null) : null;
        this.rightsRequestChangedTopic = (rightsRequestChangedTopic == null || rightsRequestChangedTopic.isBlank())
                ? DEFAULT_RIGHTS_REQUEST_CHANGED_TOPIC : rightsRequestChangedTopic.trim();
        this.outboxMaxAttempts = Math.max(0, outboxMaxAttempts);
        this.maxListWindow = Math.max(1, maxListWindow);
        this.maxExportGrants = Math.max(1, maxExportGrants);
        this.cascadeRevocationEnabled = cascadeRevocationEnabled;
        this.exportGeneratedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.rights.export.generated").register(meterRegistry.get())
                : null;
        this.cascadeRevokedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder(METRIC_CASCADE_REVOKED)
                        .description("Cascaded Data Act, mandate, and EUDI revocations triggered by rights resolution")
                        .register(meterRegistry.get())
                : null;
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
        if (auditTrailService != null) {
            auditTrailService.recordLifecycleEvent(
                    created.tenantId(),
                    null,
                    "RIGHTS_REQUEST_CREATED",
                    "RIGHTS_REQUEST",
                    created.requestId().toString(),
                    command.principal(),
                    created.driverRef(),
                    created.submittedAt(),
                    "SUCCESS",
                    created.rightType().name() + "|" + created.status().name(),
                    OutboxSupport.currentRequestCorrelationId(created.requestId().toString()));
        }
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
        List<RightsRequest> candidates = normalizedDriver != null
                ? rightsRepository.findRecentByTenantAndDriver(tenantId, normalizedDriver, maxListWindow)
                : rightsRepository.findRecentByTenant(tenantId, maxListWindow);
        return candidates.stream()
                .filter(req -> rightType == null || req.rightType() == rightType)
                .filter(req -> status == null || req.status() == status)
                .toList();
    }

    public RightsExportPayload exportRightsData(TenantId tenantId, PrincipalContext principal, UUID requestId) {
        return exportRightsData(tenantId, principal, requestId, 0, maxExportGrants);
    }

    public RightsExportPayload exportRightsData(
            TenantId tenantId,
            PrincipalContext principal,
            UUID requestId,
            Integer page,
            Integer size) {
        Objects.requireNonNull(requestId, "requestId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        RightsRequest request = requireByTenantAndId(tenantId, requestId);
        tenantScopeService.assertPrincipalCanActForDriver(principal, request.driverRef());
        int safePage = page == null ? 0 : Math.max(0, page);
        int requestedSize = size == null ? maxExportGrants : Math.max(1, size);
        int boundedSize = Math.min(requestedSize, maxExportGrants);
        Instant now = clock.instant();
        List<ConsentGrant> driverGrants;
        boolean hasMore;
        if (grantRepository != null) {
            GrantRepository.PagedGrants paged = grantRepository.findPagedByTenantAndDriver(
                    tenantId, request.driverRef(), safePage, boundedSize);
            driverGrants = paged.grants();
            hasMore = paged.hasMore();
        } else {
            List<ConsentGrant> allGrants = grantService.listGrants(tenantId, principal, request.driverRef(), null);
            int from = Math.min(safePage * boundedSize, allGrants.size());
            int to = Math.min(from + boundedSize, allGrants.size());
            driverGrants = allGrants.subList(from, to);
            hasMore = to < allGrants.size();
        }
        List<ConsentReceipt> receipts = List.of();
        if (receiptService != null && !driverGrants.isEmpty()) {
            List<UUID> latestReceiptIds = driverGrants.stream()
                    .map(ConsentGrant::latestReceiptId)
                    .distinct()
                    .toList();
            receipts = receiptService.findByTenantAndIds(tenantId, latestReceiptIds);
        }
        List<GrantService.PendingReconfirmationItem> pendingReconfirmations =
                grantService.findPendingReconfirmationsForGrants(tenantId, driverGrants, now);
        if (exportGeneratedCounter != null) {
            exportGeneratedCounter.increment();
        }
        return new RightsExportPayload(
                request.requestId(),
                tenantId.value(),
                request.driverRef(),
                request.rightType(),
                request.status(),
                request.submittedAt(),
                request.targetDueAt(),
                request.legalDueAt(),
                now,
                RightsRequest.TARGET_SLA.toDays(),
                RightsRequest.LEGAL_SLA.toDays(),
                safePage,
                boundedSize,
                hasMore,
                hasMore,
                hasMore ? safePage + 1 : null,
                List.copyOf(driverGrants),
                List.copyOf(receipts),
                pendingReconfirmations);
    }

    public RightsSlaSummary summarizeSla(TenantId tenantId, PrincipalContext principal, Instant asOfOverride) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanResolveRequests(principal);
        Instant asOf = asOfOverride != null ? asOfOverride : clock.instant();
        List<RightsRequest> fetched = rightsRepository.findRecentByTenant(tenantId, maxListWindow + 1);
        boolean truncated = fetched.size() > maxListWindow;
        List<RightsRequest> evaluated = truncated ? fetched.subList(0, maxListWindow) : fetched;
        int openCount = 0;
        int resolvedCount = 0;
        int rejectedCount = 0;
        int withinTarget7Day = 0;
        int breachingTarget7Day = 0;
        int withinLegal30Day = 0;
        int breachingLegal30Day = 0;
        for (RightsRequest req : evaluated) {
            if (req.status() == RightsRequestStatus.OPEN) {
                openCount++;
            } else if (req.status() == RightsRequestStatus.RESOLVED) {
                resolvedCount++;
            } else if (req.status() == RightsRequestStatus.REJECTED) {
                rejectedCount++;
            }
            Instant refTime = req.isClosed() && req.resolvedAt() != null ? req.resolvedAt() : asOf;
            if (refTime.isAfter(req.targetDueAt())) {
                breachingTarget7Day++;
            } else {
                withinTarget7Day++;
            }
            if (refTime.isAfter(req.legalDueAt())) {
                breachingLegal30Day++;
            } else {
                withinLegal30Day++;
            }
        }
        return new RightsSlaSummary(
                tenantId.value(),
                asOf,
                RightsRequest.TARGET_SLA.toDays(),
                RightsRequest.LEGAL_SLA.toDays(),
                evaluated.size(),
                truncated,
                openCount,
                resolvedCount,
                rejectedCount,
                withinTarget7Day,
                breachingTarget7Day,
                withinLegal30Day,
                breachingLegal30Day);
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
                if (cascadeRevocationEnabled) {
                    cascadeRevokeRelatedAuthorizations(
                            existing,
                            command.principal(),
                            command.correlationId());
                }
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
            if (auditTrailService != null) {
                auditTrailService.recordLifecycleEvent(
                        updated.tenantId(),
                        null,
                        "RIGHTS_REQUEST_UPDATED",
                        "RIGHTS_REQUEST",
                        updated.requestId().toString(),
                        command.principal(),
                        updated.driverRef(),
                        updated.updatedAt(),
                        updated.status() == RightsRequestStatus.REJECTED ? "REJECTED" : "SUCCESS",
                        updated.rightType().name() + "|" + updated.status().name(),
                        command.correlationId());
            }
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

    private void cascadeRevokeRelatedAuthorizations(
            RightsRequest request,
            PrincipalContext principal,
            String correlationId) {
        String reason = "Auto-revoked upon resolving " + request.rightType().name()
                + " rights request " + request.requestId();
        String traceparent = OutboxSupport.resolveOrGenerateTraceparent(null);
        Set<UUID> scopedGrantIds = request.targetGrantIds();
        int pageSize = Math.min(maxListWindow, 200);
        if (dataActShareService != null) {
            cascadePagedRevocations(
                    page -> dataActShareService.listShares(
                            request.tenantId(), principal, request.driverRef(), page, pageSize),
                    pageSize,
                    share -> (share.status() == DataActShareStatus.ACTIVE
                            || share.status() == DataActShareStatus.PENDING_CONFIRMATION)
                            && (scopedGrantIds.isEmpty() || scopedGrantIds.contains(share.grantId())),
                    share -> dataActShareService.revokeShare(
                            request.tenantId(), principal, share.shareId(), reason, correlationId, traceparent));
        }
        if (mandateAndMcpService != null && scopedGrantIds.isEmpty()) {
            cascadePagedRevocations(
                    page -> mandateAndMcpService.listMandatesByDriver(
                            request.tenantId(), principal, request.driverRef(), page, pageSize),
                    pageSize,
                    view -> view.effectiveStatus() == MandateStatus.ACTIVE,
                    view -> mandateAndMcpService.revokeMandate(
                            request.tenantId(), principal, view.mandate().mandateId(), reason));
        }
        if (eudiIdentityService != null && request.rightType() == RightType.ERASURE && scopedGrantIds.isEmpty()) {
            cascadePagedRevocations(
                    page -> eudiIdentityService.listBindings(
                            request.tenantId(), principal, request.driverRef(), page, pageSize),
                    pageSize,
                    binding -> binding.status() == EudiPidBindingStatus.BOUND,
                    binding -> eudiIdentityService.revokeBinding(
                            request.tenantId(), principal, binding.bindingId(),
                            reason, correlationId, traceparent));
        }
    }

    private <T> void cascadePagedRevocations(
            IntFunction<List<T>> pageFetcher,
            int pageSize,
            Predicate<T> revocablePredicate,
            Consumer<T> revoker) {
        for (int page = 0; page < MAX_CASCADE_PAGES; page++) {
            List<T> batch = pageFetcher.apply(page);
            for (T item : batch) {
                if (revocablePredicate.test(item)) {
                    revoker.accept(item);
                    recordCascadeMetric();
                }
            }
            if (batch.size() < pageSize) {
                break;
            }
        }
    }

    private void recordCascadeMetric() {
        if (cascadeRevokedCounter != null) {
            cascadeRevokedCounter.increment();
        }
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

    public record RightsExportPayload(
            UUID requestId,
            String tenantId,
            String driverRef,
            RightType rightType,
            RightsRequestStatus status,
            Instant submittedAt,
            Instant targetDueAt,
            Instant legalDueAt,
            Instant exportedAt,
            long targetSlaDays,
            long legalMaxSlaDays,
            int page,
            int pageSize,
            boolean hasMore,
            boolean truncated,
            Integer nextPage,
            List<ConsentGrant> grants,
            List<ConsentReceipt> receipts,
            List<GrantService.PendingReconfirmationItem> pendingReconfirmations) {
    }

    public record RightsSlaSummary(
            String tenantId,
            Instant asOf,
            long targetSlaDays,
            long legalMaxSlaDays,
            int totalEvaluated,
            boolean truncated,
            int openCount,
            int resolvedCount,
            int rejectedCount,
            int withinTarget7DayCount,
            int breachingTarget7DayCount,
            int withinLegal30DayCount,
            int breachingLegal30DayCount) {
    }
}
