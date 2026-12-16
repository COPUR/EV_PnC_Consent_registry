package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.audit.AuditTrailService;
import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.ConsentPurpose;
import com.evpnc.consent.registry.catalogue.RoamingHub;
import com.evpnc.consent.registry.notices.ConsentNotice;
import com.evpnc.consent.registry.notices.NoticeService;
import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.propagation.PropagationService;
import com.evpnc.consent.registry.receipts.ConsentReceipt;
import com.evpnc.consent.registry.receipts.ReceiptIssueCommand;
import com.evpnc.consent.registry.receipts.ReceiptRepository;
import com.evpnc.consent.registry.receipts.ReceiptService;
import com.evpnc.consent.registry.receipts.ReceiptStatus;
import com.evpnc.consent.registry.safeguards.SafeguardRecord;
import com.evpnc.consent.registry.safeguards.SafeguardService;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages roaming consent grant lifecycle, safeguard binding, and immediate revocation (RC-REV-001).
 */
@Service
public class GrantService {

    private final GrantRepository grantRepository;
    private final CatalogueService catalogueService;
    private final SafeguardService safeguardService;
    private final ReceiptService receiptService;
    private final NoticeService noticeService;
    private final PropagationService propagationService;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private static final int LOCK_STRIPES = 64;
    private static final String DEFAULT_GRANT_CHANGED_TOPIC = "ev.consent.grant-changed.v1";
    private static final String DEFAULT_GRANT_EVENT_LOGGED_TOPIC = "ev.consent.grant-event-logged.v1";

    private final DecisionProjectionPublisher projectionPublisher;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final String grantChangedTopic;
    private final String grantEventLoggedTopic;
    private final int outboxMaxAttempts;
    private final boolean materialReconfirmationEnabled;
    private final int maxReconfirmationScanGrants;
    private final boolean historyEnabled;
    private final int maxListWindow;
    private final int maxHistoryWindow;
    private final Counter grantReconfirmedCounter;
    private final Counter grantListedCounter;
    private final Counter grantHistoryQueriedCounter;
    private final TenantSchemaExecutor schemaExecutor;
    private final AuditTrailService auditTrailService;
    private final Object[] grantLockStripes = createStripes(LOCK_STRIPES);
    private final Set<UUID> pendingRevocationProjections = ConcurrentHashMap.newKeySet();

    public GrantService(GrantRepository g, CatalogueService c, SafeguardService s, ReceiptService r,
            NoticeService n, PropagationService p, TenantScopeService t, Clock clock) {
        this(g, c, s, r, n, p, t, clock, Optional.empty());
    }

    public GrantService(GrantRepository g, CatalogueService c, SafeguardService s, ReceiptService r,
            NoticeService n, PropagationService p, TenantScopeService t, Clock clock,
            Optional<DecisionProjectionPublisher> proj) {
        this(g, c, s, r, n, p, t, clock, proj, Optional.empty(), Optional.empty(), DEFAULT_GRANT_CHANGED_TOPIC, 0);
    }

    public GrantService(GrantRepository grantRepository, CatalogueService catalogueService,
            SafeguardService safeguardService, ReceiptService receiptService, NoticeService noticeService,
            PropagationService propagationService, TenantScopeService tenantScopeService, Clock clock,
            Optional<DecisionProjectionPublisher> projectionPublisher, Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            String grantChangedTopic,
            int outboxMaxAttempts) {
        this(grantRepository, catalogueService, safeguardService, receiptService, noticeService,
                propagationService, tenantScopeService, clock, projectionPublisher, outboxRepository,
                objectMapper, grantChangedTopic, DEFAULT_GRANT_EVENT_LOGGED_TOPIC, outboxMaxAttempts);
    }

    public GrantService(GrantRepository grantRepository, CatalogueService catalogueService,
            SafeguardService safeguardService, ReceiptService receiptService, NoticeService noticeService,
            PropagationService propagationService, TenantScopeService tenantScopeService, Clock clock,
            Optional<DecisionProjectionPublisher> projectionPublisher, Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            String grantChangedTopic,
            String grantEventLoggedTopic,
            int outboxMaxAttempts) {
        this(grantRepository, catalogueService, safeguardService, receiptService, noticeService,
                propagationService, tenantScopeService, clock, projectionPublisher, outboxRepository,
                objectMapper, Optional.empty(), Optional.empty(), Optional.empty(), grantChangedTopic,
                grantEventLoggedTopic, outboxMaxAttempts, true, 100);
    }

    public GrantService(GrantRepository grantRepository, CatalogueService catalogueService,
            SafeguardService safeguardService, ReceiptService receiptService, NoticeService noticeService,
            PropagationService propagationService, TenantScopeService tenantScopeService, Clock clock,
            Optional<DecisionProjectionPublisher> projectionPublisher, Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper, Optional<MeterRegistry> meterRegistry,
            Optional<TenantSchemaExecutor> schemaExecutor, Optional<AuditTrailService> auditTrailService,
            String grantChangedTopic, String grantEventLoggedTopic, int outboxMaxAttempts,
            boolean materialReconfirmationEnabled, int maxReconfirmationScanGrants) {
        this(grantRepository, catalogueService, safeguardService, receiptService, noticeService,
                propagationService, tenantScopeService, clock, projectionPublisher, outboxRepository,
                objectMapper, meterRegistry, schemaExecutor, auditTrailService, grantChangedTopic,
                grantEventLoggedTopic, outboxMaxAttempts, materialReconfirmationEnabled,
                maxReconfirmationScanGrants, true, 100, 100);
    }

    @Autowired
    public GrantService(GrantRepository grantRepository, CatalogueService catalogueService,
            SafeguardService safeguardService, ReceiptService receiptService, NoticeService noticeService,
            PropagationService propagationService, TenantScopeService tenantScopeService, Clock clock,
            Optional<DecisionProjectionPublisher> projectionPublisher, Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper, Optional<MeterRegistry> meterRegistry,
            Optional<TenantSchemaExecutor> schemaExecutor, Optional<AuditTrailService> auditTrailService,
            @Value("${registry.kafka.topics.grant-changed:ev.consent.grant-changed.v1}") String grantChangedTopic,
            @Value("${registry.kafka.topics.grant-event-logged:ev.consent.grant-event-logged.v1}")
            String grantEventLoggedTopic,
            @Value("${registry.outbox.max-attempts:0}") int outboxMaxAttempts,
            @Value("${registry.rights.material-reconfirmation-enabled:true}")
            boolean materialReconfirmationEnabled,
            @Value("${registry.rights.max-reconfirmation-scan-grants:100}") int maxReconfirmationScanGrants,
            @Value("${registry.grants.history-enabled:true}") boolean historyEnabled,
            @Value("${registry.grants.max-list-window:100}") int maxListWindow,
            @Value("${registry.grants.max-history-window:100}") int maxHistoryWindow) {
        this.grantRepository = Objects.requireNonNull(grantRepository, "grantRepository");
        this.catalogueService = Objects.requireNonNull(catalogueService, "catalogueService");
        this.safeguardService = Objects.requireNonNull(safeguardService, "safeguardService");
        this.receiptService = Objects.requireNonNull(receiptService, "receiptService");
        this.noticeService = Objects.requireNonNull(noticeService, "noticeService");
        this.propagationService = Objects.requireNonNull(propagationService, "propagationService");
        this.tenantScopeService = Objects.requireNonNull(tenantScopeService, "tenantScopeService");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.projectionPublisher = projectionPublisher.orElse(DecisionProjectionPublisher.NO_OP);
        this.outboxRepository = outboxRepository != null ? outboxRepository.orElse(null) : null;
        this.objectMapper = objectMapper != null ? objectMapper.orElseGet(ObjectMapper::new) : new ObjectMapper();
        this.grantChangedTopic = (grantChangedTopic == null || grantChangedTopic.isBlank())
                ? DEFAULT_GRANT_CHANGED_TOPIC : grantChangedTopic.trim();
        this.grantEventLoggedTopic = (grantEventLoggedTopic == null || grantEventLoggedTopic.isBlank())
                ? DEFAULT_GRANT_EVENT_LOGGED_TOPIC : grantEventLoggedTopic.trim();
        this.outboxMaxAttempts = Math.max(0, outboxMaxAttempts);
        this.materialReconfirmationEnabled = materialReconfirmationEnabled;
        this.maxReconfirmationScanGrants = Math.max(1, maxReconfirmationScanGrants);
        this.historyEnabled = historyEnabled;
        this.maxListWindow = Math.max(1, maxListWindow);
        this.maxHistoryWindow = Math.max(1, maxHistoryWindow);
        this.grantReconfirmedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.rights.grant.reconfirmed").register(meterRegistry.get())
                : null;
        this.grantListedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.grant.listed").register(meterRegistry.get())
                : null;
        this.grantHistoryQueriedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.grant.history.queried").register(meterRegistry.get())
                : null;
        this.schemaExecutor = schemaExecutor != null ? schemaExecutor.orElse(null) : null;
        this.auditTrailService = auditTrailService != null ? auditTrailService.orElse(null) : null;
    }

    public CreateGrantResult createGrant(CreateGrantCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        tenantScopeService.assertPrincipalMatchesScope(command.tenantId(), command.principal());
        tenantScopeService.assertPrincipalCanActForDriver(command.principal(), command.driverRef());
        ConsentSource requestedSource = command.source() != null ? command.source() : ConsentSource.MOBILE_APP;
        assertRoleAuthorizedForSource(command.principal(), requestedSource);

        String normalizedKey = normalizeIdempotencyKey(command.idempotencyKey());
        String fingerprint = buildCreateFingerprint(command);
        if (normalizedKey != null) {
            Optional<GrantRepository.IdempotencyEntry> existingEntry =
                    grantRepository.findIdempotencyEntry(command.tenantId(), "CREATE:" + normalizedKey);
            if (existingEntry.isPresent()) {
                GrantRepository.IdempotencyEntry entry = existingEntry.get();
                if (!entry.fingerprint().equals(fingerprint)) {
                    throw new DomainException(
                            ErrorKind.CONFLICT,
                            "IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key already used with a different grant payload");
                }
                ConsentGrant existing = requireByTenantAndId(command.tenantId(), entry.grantId());
                return new CreateGrantResult(existing, false);
            }
        }
        if (requestedSource != ConsentSource.EDEVLET_BRIDGE
                && findActiveUpstreamRevocation(
                        command.tenantId(),
                        command.driverRef(),
                        command.hubId(),
                        command.purposeCode()).isPresent()) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "UPSTREAM_EDEVLET_REVOKED",
                    "Upstream e-Devlet MCS revocation blocks local re-grant");
        }

        Instant now = clock.instant();
        if (command.expiresAt() != null && !command.expiresAt().isAfter(now)) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "GRANT_EXPIRY_INVALID",
                    "expiresAt must be in the future");
        }

        String language = (command.language() == null || command.language().isBlank())
                ? "tr"
                : command.language().trim().toLowerCase(Locale.ROOT);
        RoamingHub hub = catalogueService.requireActiveHub(command.tenantId(), command.hubId());
        ConsentPurpose purpose = catalogueService.requireActivePurpose(command.tenantId(), command.purposeCode());
        Optional<ConsentNotice> activeNotice = noticeService.findActiveNotice(
                command.tenantId(),
                purpose.purposeCode(),
                language);
        String pinnedNoticeVersion = activeNotice.map(ConsentNotice::noticeVersion)
                .orElse(purpose.noticeVersion());
        String pinnedNoticeHash = activeNotice.map(ConsentNotice::contentHash)
                .orElse(purpose.noticeContentHash());
        validatePinnedNotice(
                pinnedNoticeVersion,
                pinnedNoticeHash,
                command.noticeVersion(),
                command.noticeContentHash());
        Set<String> resolvedCategories = catalogueService.resolveAndValidateDataCategories(
                purpose,
                command.dataCategories());

        SafeguardService.SafeguardAssessment safeguardAssessment =
                safeguardService.evaluateHubSafeguard(command.tenantId(), hub, now);
        if (!safeguardAssessment.isValid()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    safeguardAssessment.failureCode(),
                    safeguardAssessment.failureDetail());
        }
        SafeguardRecord safeguard = safeguardAssessment.safeguard();

        UUID grantId = UUID.randomUUID();
        ConsentSource source = command.source() != null ? command.source() : ConsentSource.MOBILE_APP;
        CollectionMethod method = command.collectionMethod() != null
                ? command.collectionMethod()
                : CollectionMethod.EXPLICIT_OPT_IN;

        ConsentReceipt receipt = receiptService.issueReceipt(new ReceiptIssueCommand(
                grantId,
                command.tenantId(),
                1,
                ReceiptStatus.ACTIVE,
                command.driverRef().trim(),
                source.name(),
                method.name(),
                language,
                hub.hubId(),
                hub.displayName(),
                hub.jurisdictionCountry(),
                purpose.purposeCode(),
                purpose.title(),
                purpose.description(),
                purpose.defaultLegalBasis(),
                pinnedNoticeVersion,
                pinnedNoticeHash,
                resolvedCategories,
                safeguard.safeguardId(),
                safeguard.mechanism().name(),
                safeguard.contractReference(),
                safeguard.kvkkNotifiedAt(),
                now,
                command.expiresAt(),
                null));

        ConsentGrant grant = new ConsentGrant(
                grantId,
                command.tenantId(),
                1,
                command.driverRef().trim(),
                hub.hubId(),
                purpose.purposeCode(),
                resolvedCategories,
                GrantStatus.ACTIVE,
                purpose.defaultLegalBasis(),
                pinnedNoticeVersion,
                pinnedNoticeHash,
                safeguard.safeguardId(),
                safeguard.mechanism(),
                source,
                method,
                language,
                receipt.receiptId(),
                now,
                command.expiresAt(),
                null,
                null,
                null,
                null,
                now);

        projectionPublisher.publishGrantActive(grant, safeguard);
        grantRepository.save(grant);
        if (normalizedKey != null) {
            grantRepository.saveIdempotencyEntry(
                    command.tenantId(),
                    "CREATE:" + normalizedKey,
                    new GrantRepository.IdempotencyEntry(fingerprint, grant.grantId()));
        }
        enqueueGrantChangedEvent(grant, "ACTIVE", "RoamingGrantActive", null, null, null, null);
        if (auditTrailService != null) {
            auditTrailService.recordLifecycleEvent(
                    grant.tenantId(),
                    null,
                    "GRANT_CREATED",
                    "GRANT",
                    grant.grantId().toString(),
                    command.principal(),
                    grant.driverRef(),
                    grant.grantedAt(),
                    "SUCCESS",
                    grant.hubId() + "|" + grant.purposeCode() + "|" + grant.noticeVersion(),
                    OutboxSupport.currentRequestCorrelationId(grant.grantId().toString()));
        }
        return new CreateGrantResult(grant, true);
    }

    public ConsentGrant revokeGrant(RevokeGrantCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Objects.requireNonNull(command.grantId(), "grantId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(command.tenantId(), command.principal());

        RevocationReasonCode reasonCode = command.reasonCode() != null
                ? command.reasonCode()
                : RevocationReasonCode.USER_WITHDREW_CONSENT;
        String initiatedBy = (command.initiatedBy() == null || command.initiatedBy().isBlank())
                ? defaultInitiatedBy(command.principal().role())
                : command.initiatedBy().trim();
        String reasonDetail = command.reasonDetail() != null ? command.reasonDetail().trim() : null;
        String normalizedKey = normalizeIdempotencyKey(command.idempotencyKey());
        String fingerprint = command.grantId() + "|" + reasonCode.name() + "|"
                + (reasonDetail == null ? "" : reasonDetail);

        if (normalizedKey != null) {
            Optional<GrantRepository.IdempotencyEntry> existingEntry =
                    grantRepository.findIdempotencyEntry(command.tenantId(), "REVOKE:" + normalizedKey);
            if (existingEntry.isPresent()) {
                GrantRepository.IdempotencyEntry entry = existingEntry.get();
                if (!entry.fingerprint().equals(fingerprint)) {
                    throw new DomainException(
                            ErrorKind.CONFLICT,
                            "IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key already used with a different revocation request");
                }
                ConsentGrant existing = requireByTenantAndId(command.tenantId(), entry.grantId());
                tenantScopeService.assertPrincipalCanActForDriver(command.principal(), existing.driverRef());
                flushPendingRevocationProjection(existing);
                return existing;
            }
        }

        Object lock = grantLockStripes[Math.floorMod(command.grantId().hashCode(), LOCK_STRIPES)];
        synchronized (lock) {
            ConsentGrant existing = requireByTenantAndId(command.tenantId(), command.grantId());
            tenantScopeService.assertPrincipalCanActForDriver(command.principal(), existing.driverRef());

            if (existing.status() == GrantStatus.REVOKED) {
                if (normalizedKey != null) {
                    grantRepository.saveIdempotencyEntry(
                            command.tenantId(),
                            "REVOKE:" + normalizedKey,
                            new GrantRepository.IdempotencyEntry(fingerprint, existing.grantId()));
                }
                flushPendingRevocationProjection(existing);
                return existing;
            }

            Instant revokedAt = clock.instant();
            RoamingHub hub = catalogueService.findHub(command.tenantId(), existing.hubId())
                    .orElse(new RoamingHub(
                            command.tenantId(),
                            existing.hubId(),
                            existing.hubId(),
                            "TR",
                            true,
                            revokedAt));
            ConsentPurpose purpose = catalogueService.findPurpose(command.tenantId(), existing.purposeCode())
                    .orElse(new ConsentPurpose(
                            command.tenantId(),
                            existing.purposeCode(),
                            existing.purposeCode(),
                            "",
                            existing.dataCategories(),
                            existing.legalBasis(),
                            existing.noticeVersion(),
                            existing.noticeContentHash(),
                            true,
                            revokedAt));
            Optional<SafeguardRecord> maybeSafeguard =
                    safeguardService.findForHub(command.tenantId(), existing.hubId());

            int nextVersion = existing.version() + 1;
            ConsentReceipt revocationReceipt = receiptService.issueReceipt(new ReceiptIssueCommand(
                    existing.grantId(),
                    existing.tenantId(),
                    nextVersion,
                    ReceiptStatus.REVOKED,
                    existing.driverRef(),
                    existing.source().name(),
                    existing.collectionMethod().name(),
                    existing.language(),
                    hub.hubId(),
                    hub.displayName(),
                    hub.jurisdictionCountry(),
                    purpose.purposeCode(),
                    purpose.title(),
                    purpose.description(),
                    existing.legalBasis(),
                    existing.noticeVersion(),
                    existing.noticeContentHash(),
                    existing.dataCategories(),
                    existing.safeguardId(),
                    existing.safeguardMechanism().name(),
                    maybeSafeguard.map(SafeguardRecord::contractReference).orElse("UNKNOWN"),
                    maybeSafeguard.map(SafeguardRecord::kvkkNotifiedAt).orElse(null),
                    existing.grantedAt(),
                    existing.expiresAt(),
                    revokedAt));

            ConsentGrant revoked = existing.revoke(
                    revokedAt,
                    reasonCode,
                    reasonDetail,
                    initiatedBy,
                    revocationReceipt.receiptId());
            grantRepository.save(revoked);
            GrantRevokedEvent revokedEvent = grantRepository.saveRevocationEvent(GrantRevokedEvent.fromGrant(
                    revoked,
                    initiatedBy,
                    command.correlationId()));
            propagationService.enqueueRevocation(new PropagationService.EnqueueRevocationCommand(
                    revoked.tenantId(),
                    revoked.grantId(),
                    revokedEvent.eventId(),
                    revoked.version(),
                    revoked.driverRef(),
                    revoked.hubId(),
                    revoked.purposeCode(),
                    revoked.revocationReason().name(),
                    revokedAt,
                    command.correlationId()));
            if (normalizedKey != null) {
                grantRepository.saveIdempotencyEntry(
                        command.tenantId(),
                        "REVOKE:" + normalizedKey,
                        new GrantRepository.IdempotencyEntry(fingerprint, revoked.grantId()));
            }
            enqueueGrantChangedEvent(
                    revoked,
                    "REVOKED",
                    "RoamingGrantRevoked",
                    revokedEvent.eventId(),
                    revoked.revocationReason().name(),
                    initiatedBy,
                    revokedEvent);
            pendingRevocationProjections.add(revoked.grantId());
            projectionPublisher.publishGrantRevoked(revoked);
            pendingRevocationProjections.remove(revoked.grantId());
            if (auditTrailService != null) {
                auditTrailService.recordLifecycleEvent(
                        revoked.tenantId(),
                        revokedEvent.eventId(),
                        "GRANT_REVOKED",
                        "GRANT",
                        revoked.grantId().toString(),
                        command.principal(),
                        revoked.driverRef(),
                        revoked.revokedAt(),
                        "SUCCESS",
                        revoked.hubId() + "|" + revoked.purposeCode() + "|" + revoked.revocationReason().name(),
                        revokedEvent.correlationId());
            }
            return revoked;
        }
    }

    private void enqueueGrantChangedEvent(ConsentGrant grant, String status, String eventType, UUID eventIdOverride,
            String reasonCode, String initiatedBy, GrantRevokedEvent revokedEvent) {
        if (outboxRepository == null) {
            return;
        }
        String tenantValue = grant.tenantId().value();
        UUID eventId = eventIdOverride != null ? eventIdOverride
                : DeterministicEventId.forGrantChanged(tenantValue, grant.grantId(), grant.version(), status);
        Instant occurredAt = "REVOKED".equals(status) && grant.revokedAt() != null
                ? grant.revokedAt() : grant.updatedAt();
        String rawCorr = revokedEvent != null ? revokedEvent.correlationId() : null;
        String corr = (rawCorr != null && !rawCorr.isBlank()) ? rawCorr.trim()
                : OutboxSupport.currentRequestCorrelationId(grant.grantId().toString());
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "eventId", eventId, "eventType", eventType, "eventVersion", 1, "occurredAt", occurredAt,
                "tenantId", tenantValue, "grantId", grant.grantId(),
                "mandateId", "mnd-" + grant.grantId().toString().substring(0, 8), "version", grant.version(),
                "driverRef", grant.driverRef(), "hubId", grant.hubId(), "purposeCode", grant.purposeCode(),
                "purposes", List.of(grant.purposeCode()), "dataCategories", List.copyOf(grant.dataCategories()),
                "source", grant.source().name(),
                "status", status, "safeguardId", grant.safeguardId(), "receiptId", grant.latestReceiptId(),
                "grantedAt", grant.grantedAt(), "expiresAt", grant.expiresAt(), "revokedAt", grant.revokedAt(),
                "reasonCode", reasonCode, "initiatedBy", initiatedBy,
                "propagationDeadlineAt", revokedEvent != null ? revokedEvent.propagationDeadlineAt() : null,
                "partners", List.of(), "correlationId", corr, "updatedAt", grant.updatedAt());
        String key = tenantValue.toLowerCase(Locale.ROOT) + ":" + grant.grantId().toString().toLowerCase(Locale.ROOT);
        OutboxSupport.enqueueEvent(outboxRepository, objectMapper, tenantValue, OutboxSupport.AGGREGATE_CONSENT_GRANT,
                grant.grantId(), grant.version(), grant.driverRef(), eventId, eventType,
                grantChangedTopic, key, payload, corr, grant.grantId(), outboxMaxAttempts, occurredAt);

        String logEventType = "REVOKED".equals(status)
                ? "GrantRevoked"
                : ("RECONFIRMED".equals(status) ? "GrantReconfirmed" : "GrantCreated");
        UUID logEventId = DeterministicEventId.forGrantEventLogged(
                tenantValue, grant.grantId(), grant.version(), logEventType);
        Map<String, Object> logPayload = OutboxSupport.orderedMap(
                "eventId", logEventId, "eventType", logEventType, "eventVersion", 1, "occurredAt", occurredAt,
                "tenantId", tenantValue, "grantId", grant.grantId(),
                "mandateId", "mnd-" + grant.grantId().toString().substring(0, 8), "version", grant.version(),
                "driverRef", grant.driverRef(), "hubId", grant.hubId(), "purposeCode", grant.purposeCode(),
                "dataCategories", List.copyOf(grant.dataCategories()),
                "source", grant.source().name(),
                "status", status, "receiptId", grant.latestReceiptId(),
                "reasonCode", reasonCode, "initiatedBy", initiatedBy,
                "correlationId", corr, "updatedAt", grant.updatedAt());
        OutboxSupport.enqueueEvent(outboxRepository, objectMapper, tenantValue, OutboxSupport.AGGREGATE_CONSENT_GRANT,
                grant.grantId(), grant.version(), grant.driverRef(), logEventId, logEventType,
                grantEventLoggedTopic, key, logPayload, corr, grant.grantId(), outboxMaxAttempts, occurredAt);
    }

    private void flushPendingRevocationProjection(ConsentGrant grant) {
        if (grant.status() == GrantStatus.REVOKED
                && pendingRevocationProjections.contains(grant.grantId())) {
            projectionPublisher.publishGrantRevoked(grant);
            pendingRevocationProjections.remove(grant.grantId());
        }
    }

    private static Object[] createStripes(int count) {
        Object[] stripes = new Object[count];
        for (int i = 0; i < count; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    public PendingReconfirmationsSummary findPendingReconfirmations(
            TenantId tenantId,
            PrincipalContext principal,
            String driverRef) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String resolvedDriver = resolveScopedDriverRef(principal, driverRef);
        tenantScopeService.assertPrincipalCanActForDriver(principal, resolvedDriver);
        Instant now = clock.instant();
        if (!materialReconfirmationEnabled) {
            return new PendingReconfirmationsSummary(resolvedDriver, now, 0, List.of());
        }
        List<PendingReconfirmationItem> items = findPendingReconfirmationsForDriver(tenantId, resolvedDriver, now);
        return new PendingReconfirmationsSummary(resolvedDriver, now, items.size(), items);
    }

    public List<PendingReconfirmationItem> findPendingReconfirmationsForDriver(
            TenantId tenantId,
            String driverRef,
            Instant at) {
        if (!materialReconfirmationEnabled || driverRef == null || driverRef.isBlank()) {
            return List.of();
        }
        List<ConsentGrant> driverGrants = grantRepository.findRecentActiveByTenantAndDriver(
                tenantId, driverRef.trim(), maxReconfirmationScanGrants);
        return findPendingReconfirmationsForGrants(tenantId, driverGrants, at);
    }

    public List<PendingReconfirmationItem> findPendingReconfirmationsForGrants(
            TenantId tenantId,
            List<ConsentGrant> driverGrants,
            Instant at) {
        if (!materialReconfirmationEnabled || driverGrants == null || driverGrants.isEmpty()) {
            return List.of();
        }
        Map<String, Optional<ConsentNotice>> noticeCache = new HashMap<>();
        List<PendingReconfirmationItem> pending = new java.util.ArrayList<>();
        for (ConsentGrant grant : driverGrants) {
            if (grant.effectiveStatusAt(at) != GrantStatus.ACTIVE) {
                continue;
            }
            String cacheKey = grant.purposeCode() + "|" + grant.language();
            Optional<ConsentNotice> active = noticeCache.computeIfAbsent(cacheKey, ignored ->
                    noticeService.findActiveNotice(tenantId, grant.purposeCode(), grant.language()));
            if (active.isEmpty()) {
                continue;
            }
            ConsentNotice notice = active.get();
            if (notice.materialChange()
                    && (!grant.noticeVersion().equals(notice.noticeVersion())
                            || !grant.noticeContentHash().equals(notice.contentHash()))) {
                pending.add(new PendingReconfirmationItem(
                        grant.grantId(),
                        grant.hubId(),
                        grant.purposeCode(),
                        grant.language(),
                        grant.noticeVersion(),
                        grant.noticeContentHash(),
                        notice.noticeId(),
                        notice.noticeVersion(),
                        notice.contentHash(),
                        notice.materialChange(),
                        notice.publishedAt(),
                        "MATERIAL_NOTICE_RECONFIRMATION_REQUIRED"));
            }
        }
        return List.copyOf(pending);
    }

    @Transactional
    public ConsentGrant reconfirmGrant(ReconfirmGrantCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Objects.requireNonNull(command.grantId(), "grantId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(command.tenantId(), command.principal());
        if (command.source() != null) {
            assertRoleAuthorizedForSource(command.principal(), command.source());
        }
        if (!materialReconfirmationEnabled) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "RECONFIRMATION_DISABLED",
                    "Material notice re-confirmation is currently disabled");
        }
        String normalizedKey = normalizeIdempotencyKey(command.idempotencyKey());
        String fingerprint = buildReconfirmFingerprint(command);
        if (normalizedKey != null) {
            Optional<GrantRepository.IdempotencyEntry> existingEntry =
                    grantRepository.findIdempotencyEntry(command.tenantId(), "RECONFIRM:" + normalizedKey);
            if (existingEntry.isPresent()) {
                GrantRepository.IdempotencyEntry entry = existingEntry.get();
                if (!entry.fingerprint().equals(fingerprint)) {
                    throw new DomainException(
                            ErrorKind.CONFLICT,
                            "IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key already used with a different reconfirmation payload");
                }
                ConsentGrant existing = requireByTenantAndId(command.tenantId(), entry.grantId());
                tenantScopeService.assertPrincipalCanActForDriver(command.principal(), existing.driverRef());
                return existing;
            }
        }

        if (schemaExecutor != null) {
            return schemaExecutor.executeInTenantSchemaLocked(command.tenantId(), "grant_reconfirm", () ->
                    reconfirmGrantLocked(command, normalizedKey, fingerprint));
        }
        Object stripe = grantLockStripes[Math.floorMod(command.grantId().hashCode(), grantLockStripes.length)];
        synchronized (stripe) {
            return reconfirmGrantLocked(command, normalizedKey, fingerprint);
        }
    }

    private ConsentGrant reconfirmGrantLocked(
            ReconfirmGrantCommand command,
            String normalizedKey,
            String fingerprint) {
            ConsentGrant existing = requireByTenantAndId(command.tenantId(), command.grantId());
            tenantScopeService.assertPrincipalCanActForDriver(command.principal(), existing.driverRef());
            Instant now = clock.instant();
            if (existing.effectiveStatusAt(now) != GrantStatus.ACTIVE) {
                throw new DomainException(
                        ErrorKind.CONFLICT,
                        "GRANT_NOT_ACTIVE",
                        "Only ACTIVE consent grants can be re-confirmed");
            }
            String targetLanguage = (command.language() == null || command.language().isBlank())
                    ? existing.language()
                    : command.language().trim().toLowerCase(Locale.ROOT);
            ConsentNotice activeNotice = noticeService.findActiveNotice(
                    command.tenantId(), existing.purposeCode(), targetLanguage)
                    .orElseThrow(() -> new DomainException(
                            ErrorKind.CONFLICT,
                            "ACTIVE_NOTICE_MISSING",
                            "No active privacy notice found for " + existing.purposeCode()
                                    + " (" + targetLanguage + ")"));
            validatePinnedNotice(
                    activeNotice.noticeVersion(),
                    activeNotice.contentHash(),
                    command.expectedNoticeVersion(),
                    command.expectedNoticeContentHash());

            RoamingHub hub = catalogueService.requireActiveHub(command.tenantId(), existing.hubId());
            ConsentPurpose purpose = catalogueService.requireActivePurpose(
                    command.tenantId(), existing.purposeCode());
            SafeguardService.SafeguardAssessment safeguardAssessment =
                    safeguardService.evaluateHubSafeguard(command.tenantId(), hub, now);
            if (!safeguardAssessment.isValid()) {
                throw new DomainException(
                        ErrorKind.BAD_REQUEST,
                        safeguardAssessment.failureCode(),
                        safeguardAssessment.failureDetail());
            }
            SafeguardRecord safeguard = safeguardAssessment.safeguard();
            ConsentSource nextSource = command.source() != null
                    ? command.source()
                    : ((existing.source() == ConsentSource.EDEVLET_BRIDGE
                                    || existing.source() == ConsentSource.DPO_CONSOLE)
                            && command.principal().role() == PrincipalRole.DRIVER
                            ? ConsentSource.MOBILE_APP
                            : existing.source());
            assertRoleAuthorizedForSource(command.principal(), nextSource);
            CollectionMethod nextMethod = command.collectionMethod() != null
                    ? command.collectionMethod()
                    : existing.collectionMethod();
            ConsentReceipt receipt = receiptService.issueReceipt(new ReceiptIssueCommand(
                    existing.grantId(),
                    command.tenantId(),
                    existing.version() + 1,
                    ReceiptStatus.ACTIVE,
                    existing.driverRef(),
                    nextSource.name(),
                    nextMethod.name(),
                    targetLanguage,
                    hub.hubId(),
                    hub.displayName(),
                    hub.jurisdictionCountry(),
                    purpose.purposeCode(),
                    purpose.title(),
                    purpose.description(),
                    existing.legalBasis(),
                    activeNotice.noticeVersion(),
                    activeNotice.contentHash(),
                    existing.dataCategories(),
                    safeguard.safeguardId(),
                    safeguard.mechanism().name(),
                    safeguard.contractReference(),
                    safeguard.kvkkNotifiedAt(),
                    now,
                    existing.expiresAt(),
                    null));
            ConsentGrant reconfirmed = existing.reconfirm(
                    activeNotice.noticeVersion(),
                    activeNotice.contentHash(),
                    nextSource,
                    nextMethod,
                    targetLanguage,
                    receipt.receiptId(),
                    now);
            grantRepository.save(reconfirmed);
            if (normalizedKey != null) {
                grantRepository.saveIdempotencyEntry(
                        command.tenantId(),
                        "RECONFIRM:" + normalizedKey,
                        new GrantRepository.IdempotencyEntry(fingerprint, reconfirmed.grantId()));
            }
            enqueueGrantChangedEvent(
                    reconfirmed,
                    "RECONFIRMED",
                    "RoamingGrantReconfirmed",
                    null,
                    "MATERIAL_NOTICE_RECONFIRMED",
                    defaultInitiatedBy(command.principal().role()),
                    null);
            projectionPublisher.publishGrantActive(reconfirmed, safeguard);
            if (grantReconfirmedCounter != null) {
                grantReconfirmedCounter.increment();
            }
            if (auditTrailService != null) {
                auditTrailService.recordLifecycleEvent(
                        reconfirmed.tenantId(),
                        null,
                        "RECEIPT_ISSUED",
                        "GRANT",
                        reconfirmed.grantId().toString(),
                        command.principal(),
                        reconfirmed.driverRef(),
                        reconfirmed.updatedAt(),
                        "SUCCESS",
                        reconfirmed.hubId() + "|" + reconfirmed.purposeCode()
                                + "|" + reconfirmed.noticeVersion(),
                        OutboxSupport.currentRequestCorrelationId(reconfirmed.grantId().toString()));
            }
            return reconfirmed;
    }

    private static String resolveScopedDriverRef(PrincipalContext principal, String requestedDriverRef) {
        if (principal.role() == PrincipalRole.DRIVER) {
            if (requestedDriverRef != null && !requestedDriverRef.isBlank()
                    && !principal.principalId().equals(requestedDriverRef.trim())) {
                throw new DomainException(
                        ErrorKind.FORBIDDEN,
                        "PRINCIPAL_DRIVER_MISMATCH",
                        "Driver principal may only query its own consent grants");
            }
            return principal.principalId();
        }
        if (requestedDriverRef == null || requestedDriverRef.isBlank()) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "DRIVER_REF_MISSING",
                    "driverRef query parameter is required");
        }
        return requestedDriverRef.trim();
    }

    private static String buildReconfirmFingerprint(ReconfirmGrantCommand command) {
        return String.join(
                "|",
                command.grantId().toString(),
                command.expectedNoticeVersion() == null ? "" : command.expectedNoticeVersion().trim(),
                command.expectedNoticeContentHash() == null ? "" : command.expectedNoticeContentHash().trim(),
                command.source() == null ? "" : command.source().name(),
                command.collectionMethod() == null ? "" : command.collectionMethod().name(),
                command.language() == null ? "" : command.language().trim().toLowerCase(Locale.ROOT));
    }

    public ConsentGrant getGrant(TenantId tenantId, PrincipalContext principal, UUID grantId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        ConsentGrant grant = requireByTenantAndId(tenantId, grantId);
        tenantScopeService.assertPrincipalCanActForDriver(principal, grant.driverRef());
        return grant;
    }

    public List<ConsentGrant> listGrants(
            TenantId tenantId,
            PrincipalContext principal,
            String driverRef,
            String hubId) {
        return listGrants(tenantId, principal, driverRef, hubId, 0, maxListWindow);
    }

    public List<ConsentGrant> listGrants(
            TenantId tenantId,
            PrincipalContext principal,
            String driverRef,
            String hubId,
            Integer page,
            Integer size) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        String effectiveDriverRef = driverRef;
        if (principal.role() == PrincipalRole.DRIVER) {
            if (driverRef != null && !driverRef.isBlank()
                    && !principal.principalId().equals(driverRef.trim())) {
                throw new DomainException(
                        ErrorKind.FORBIDDEN,
                        "PRINCIPAL_DRIVER_MISMATCH",
                        "Driver principal may only query its own consent grants");
            }
            effectiveDriverRef = principal.principalId();
        }
        String normalizedDriver = (effectiveDriverRef == null || effectiveDriverRef.isBlank())
                ? null
                : effectiveDriverRef.trim();
        String normalizedHub = (hubId == null || hubId.isBlank())
                ? null
                : hubId.trim().toLowerCase(Locale.ROOT);
        int safePage = page == null ? 0 : Math.max(0, page);
        int requestedSize = size == null ? maxListWindow : Math.max(1, size);
        int boundedSize = Math.min(requestedSize, maxListWindow);
        List<ConsentGrant> grants = grantRepository.findFiltered(
                tenantId, normalizedDriver, normalizedHub, safePage, boundedSize);
        if (grantListedCounter != null) {
            grantListedCounter.increment();
        }
        return grants;
    }

    public GrantHistorySummary getGrantHistory(
            TenantId tenantId,
            PrincipalContext principal,
            UUID grantId,
            Integer limit) {
        if (!historyEnabled) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "GRANT_HISTORY_DISABLED",
                    "Grant history query is disabled by configuration");
        }
        ConsentGrant grant = getGrant(tenantId, principal, grantId);
        int boundedLimit = limit == null
                ? maxHistoryWindow
                : Math.min(Math.max(1, limit), maxHistoryWindow);
        ReceiptRepository.PagedReceipts pagedReceipts = receiptService.listForGrantBounded(
                tenantId, grantId, boundedLimit);
        List<GrantRevokedEvent> revocationEvents = grantRepository.findRevocationEventsByGrantBounded(
                tenantId, grantId, boundedLimit);
        if (grantHistoryQueriedCounter != null) {
            grantHistoryQueriedCounter.increment();
        }
        return new GrantHistorySummary(
                grant,
                pagedReceipts.receipts(),
                revocationEvents,
                pagedReceipts.hasMore());
    }

    public Optional<ConsentGrant> findLatestGrantForEvaluation(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String purposeCode) {
        List<ConsentGrant> matches = grantRepository.findByTenantDriverHubPurpose(
                tenantId,
                driverRef,
                hubId,
                purposeCode);
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        Optional<ConsentGrant> activeUpstreamRevocation = findActiveUpstreamRevocation(matches);
        if (activeUpstreamRevocation.isPresent()) {
            return activeUpstreamRevocation;
        }
        Map<ConsentSource, ConsentGrant> latestPerSource = new LinkedHashMap<>();
        for (ConsentGrant candidate : matches) {
            latestPerSource.putIfAbsent(candidate.source(), candidate);
        }
        for (ConsentGrant latestBySource : latestPerSource.values()) {
            if (latestBySource.status() == GrantStatus.REVOKED
                    && latestBySource.revocationReason() != RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED
                    && latestBySource.revocationReason() != RevocationReasonCode.USER_WITHDREW_CONSENT) {
                return Optional.of(latestBySource);
            }
        }
        return Optional.of(matches.get(0));
    }

    public Optional<ConsentGrant> findActiveUpstreamRevocation(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String purposeCode) {
        if (driverRef == null || driverRef.isBlank()
                || hubId == null || hubId.isBlank()
                || purposeCode == null || purposeCode.isBlank()) {
            return Optional.empty();
        }
        return findActiveUpstreamRevocation(grantRepository.findByTenantDriverHubPurpose(
                tenantId,
                driverRef,
                hubId,
                purposeCode));
    }

    private static Optional<ConsentGrant> findActiveUpstreamRevocation(List<ConsentGrant> matches) {
        for (ConsentGrant candidate : matches) {
            if (candidate.status() == GrantStatus.REVOKED
                    && candidate.revocationReason() == RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED) {
                return Optional.of(candidate);
            }
            if (candidate.source() == ConsentSource.EDEVLET_BRIDGE) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    public void assertPrincipalCanActFor(TenantId tenantId, PrincipalContext principal, String driverRef) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        tenantScopeService.assertPrincipalCanActForDriver(principal, driverRef);
    }

    public static void assertRoleAuthorizedForSource(PrincipalContext principal, ConsentSource source) {
        if (principal == null || source == null) {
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

    public ConsentGrant recordUpstreamRevocationMarker(
            TenantId tenantId,
            PrincipalContext principal,
            ConsentGrant referenceGrant,
            String detail,
            String correlationId) {
        Objects.requireNonNull(referenceGrant, "referenceGrant must not be null");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        tenantScopeService.assertPrincipalCanActForDriver(principal, referenceGrant.driverRef());
        assertRoleAuthorizedForSource(principal, ConsentSource.EDEVLET_BRIDGE);
        Instant now = clock.instant();
        Instant safeExpiry = (referenceGrant.expiresAt() != null && referenceGrant.expiresAt().isAfter(now))
                ? referenceGrant.expiresAt() : null;
        ConsentGrant marker = new ConsentGrant(
                UUID.randomUUID(),
                tenantId,
                1,
                referenceGrant.driverRef(),
                referenceGrant.hubId(),
                referenceGrant.purposeCode(),
                referenceGrant.dataCategories(),
                GrantStatus.REVOKED,
                referenceGrant.legalBasis(),
                referenceGrant.noticeVersion(),
                referenceGrant.noticeContentHash(),
                referenceGrant.safeguardId(),
                referenceGrant.safeguardMechanism(),
                ConsentSource.EDEVLET_BRIDGE,
                CollectionMethod.EDEVLET_CONSENT_BRIDGE,
                referenceGrant.language(),
                referenceGrant.latestReceiptId(),
                now,
                safeExpiry,
                now,
                RevocationReasonCode.UPSTREAM_EDEVLET_REVOKED,
                detail,
                ConsentSource.EDEVLET_BRIDGE.name(),
                now);
        grantRepository.save(marker);
        GrantRevokedEvent revokedEvent = grantRepository.saveRevocationEvent(GrantRevokedEvent.fromGrant(
                marker,
                ConsentSource.EDEVLET_BRIDGE.name(),
                correlationId));
        enqueueGrantChangedEvent(
                marker,
                "REVOKED",
                "RoamingGrantRevoked",
                revokedEvent.eventId(),
                marker.revocationReason().name(),
                ConsentSource.EDEVLET_BRIDGE.name(),
                revokedEvent);
        return marker;
    }

    public boolean hasActiveGrantForOtherPurpose(
            TenantId tenantId,
            String driverRef,
            String hubId,
            String excludedPurposeCode,
            Instant at) {
        String normalizedExcluded = excludedPurposeCode.trim().toUpperCase(Locale.ROOT);
        return grantRepository.findByTenantDriverAndHub(tenantId, driverRef, hubId).stream()
                .filter(grant -> !grant.purposeCode().equals(normalizedExcluded))
                .anyMatch(grant -> grant.effectiveStatusAt(at) == GrantStatus.ACTIVE);
    }

    public List<GrantRevokedEvent> listRevocationEvents(TenantId tenantId) {
        return grantRepository.findRevocationEventsByTenant(tenantId);
    }

    private ConsentGrant requireByTenantAndId(TenantId tenantId, UUID grantId) {
        return grantRepository.findByTenantAndId(tenantId, grantId)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.NOT_FOUND,
                        "GRANT_NOT_FOUND",
                        "Consent grant not found in tenant scope: " + grantId));
    }

    private static void validatePinnedNotice(
            String expectedVersion,
            String expectedHash,
            String requestedNoticeVersion,
            String requestedNoticeHash) {
        if (requestedNoticeVersion != null && !requestedNoticeVersion.isBlank()
                && !expectedVersion.equals(requestedNoticeVersion.trim())) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_VERSION_MISMATCH",
                    "Requested noticeVersion does not match active catalogue version " + expectedVersion);
        }
        if (requestedNoticeHash != null && !requestedNoticeHash.isBlank()
                && !expectedHash.equalsIgnoreCase(requestedNoticeHash.trim())) {
            throw new DomainException(
                    ErrorKind.BAD_REQUEST,
                    "NOTICE_HASH_MISMATCH",
                    "Requested noticeContentHash does not match pinned catalogue notice hash");
        }
    }

    private static String normalizeIdempotencyKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        return rawKey.trim();
    }

    private static String buildCreateFingerprint(CreateGrantCommand command) {
        String driver = command.driverRef() == null ? "" : command.driverRef().trim();
        String hub = command.hubId() == null ? "" : command.hubId().trim().toLowerCase(Locale.ROOT);
        String purpose = command.purposeCode() == null
                ? ""
                : command.purposeCode().trim().toUpperCase(Locale.ROOT);
        String categories = command.dataCategories() == null
                ? ""
                : String.join(",", new TreeSet<>(command.dataCategories()));
        String expiry = command.expiresAt() == null ? "" : command.expiresAt().toString();
        String noticeVer = command.noticeVersion() == null ? "" : command.noticeVersion().trim();
        String noticeHash = command.noticeContentHash() == null ? "" : command.noticeContentHash().trim();
        return String.join("|", driver, hub, purpose, categories, expiry, noticeVer, noticeHash);
    }

    private static String defaultInitiatedBy(PrincipalRole role) {
        switch (role) {
            case DRIVER:
                return "DATA_SUBJECT";
            case DPO:
                return "DPO";
            case ADMIN:
                return "SYSTEM";
            case EMSP_SERVICE:
                return "EMSP_SERVICE";
            case EDEVLET_BRIDGE:
                return "EDEVLET_BRIDGE";
            default:
                return "SYSTEM";
        }
    }

    public record CreateGrantCommand(
            TenantId tenantId,
            PrincipalContext principal,
            String driverRef,
            String hubId,
            String purposeCode,
            Set<String> dataCategories,
            ConsentSource source,
            CollectionMethod collectionMethod,
            String language,
            String noticeVersion,
            String noticeContentHash,
            Instant expiresAt,
            String idempotencyKey) {
    }

    public record CreateGrantResult(ConsentGrant grant, boolean created) {
    }

    public record RevokeGrantCommand(
            TenantId tenantId,
            PrincipalContext principal,
            UUID grantId,
            RevocationReasonCode reasonCode,
            String initiatedBy,
            String reasonDetail,
            String idempotencyKey,
            String correlationId) {
    }

    public record ReconfirmGrantCommand(
            TenantId tenantId,
            PrincipalContext principal,
            UUID grantId,
            String expectedNoticeVersion,
            String expectedNoticeContentHash,
            ConsentSource source,
            CollectionMethod collectionMethod,
            String language,
            String idempotencyKey) {
    }

    public record PendingReconfirmationItem(
            UUID grantId,
            String hubId,
            String purposeCode,
            String language,
            String grantedNoticeVersion,
            String grantedNoticeContentHash,
            UUID activeNoticeId,
            String activeNoticeVersion,
            String activeNoticeContentHash,
            boolean materialChange,
            Instant noticePublishedAt,
            String reasonCode) {
    }

    public record PendingReconfirmationsSummary(
            String driverRef,
            Instant evaluatedAt,
            int pendingCount,
            List<PendingReconfirmationItem> grants) {
    }

    public record GrantHistorySummary(
            ConsentGrant grant,
            List<ConsentReceipt> receipts,
            List<GrantRevokedEvent> revocationEvents,
            boolean truncated) {
    }
}
