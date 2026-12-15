package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.audit.AuditTrailService;
import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.RoamingHub;
import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages tenant-scoped KVKK cross-border safeguard registrations and status transitions
 * (RC-LEGAL-001..003).
 */
@Service
public class SafeguardService {

    private static final String DEFAULT_SAFEGUARD_CHANGED_TOPIC = "ev.consent.safeguard-changed.v1";

    private final SafeguardRepository safeguardRepository;
    private final CatalogueService catalogueService;
    private final Clock clock;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final String safeguardChangedTopic;
    private final int outboxMaxAttempts;
    private final AuditTrailService auditTrailService;
    private final ConcurrentMap<String, Object> hubLocks = new ConcurrentHashMap<>();

    public SafeguardService(
            SafeguardRepository safeguardRepository,
            CatalogueService catalogueService,
            Clock clock) {
        this(safeguardRepository, catalogueService, clock, Optional.empty(), Optional.empty(),
                Optional.empty(), DEFAULT_SAFEGUARD_CHANGED_TOPIC, 0);
    }

    public SafeguardService(
            SafeguardRepository safeguardRepository,
            CatalogueService catalogueService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            String safeguardChangedTopic,
            int outboxMaxAttempts) {
        this(safeguardRepository, catalogueService, clock, outboxRepository, objectMapper,
                Optional.empty(), safeguardChangedTopic, outboxMaxAttempts);
    }

    @Autowired
    public SafeguardService(
            SafeguardRepository safeguardRepository,
            CatalogueService catalogueService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<AuditTrailService> auditTrailService,
            @Value("${registry.kafka.topics.safeguard-changed:ev.consent.safeguard-changed.v1}")
            String safeguardChangedTopic,
            @Value("${registry.outbox.max-attempts:0}") int outboxMaxAttempts) {
        this.safeguardRepository = Objects.requireNonNull(
                safeguardRepository,
                "safeguardRepository must not be null");
        this.catalogueService = Objects.requireNonNull(
                catalogueService,
                "catalogueService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.outboxRepository = outboxRepository != null ? outboxRepository.orElse(null) : null;
        this.objectMapper = objectMapper != null ? objectMapper.orElseGet(ObjectMapper::new) : new ObjectMapper();
        this.auditTrailService = auditTrailService != null ? auditTrailService.orElse(null) : null;
        this.safeguardChangedTopic = (safeguardChangedTopic == null || safeguardChangedTopic.isBlank())
                ? DEFAULT_SAFEGUARD_CHANGED_TOPIC : safeguardChangedTopic.trim();
        this.outboxMaxAttempts = Math.max(0, outboxMaxAttempts);
    }

    public SafeguardRecord registerSafeguard(RegisterSafeguardCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        RoamingHub hub = catalogueService.requireActiveHub(command.tenantId(), command.hubId());
        Object lock = hubLocks.computeIfAbsent(
                command.tenantId().value().toLowerCase(Locale.ROOT) + ":" + hub.hubId(),
                ignored -> new Object());
        synchronized (lock) {
            Instant now = clock.instant();
            Instant signedAt = command.signedAt() != null ? command.signedAt() : now;
            Instant effectiveFrom = command.effectiveFrom() != null ? command.effectiveFrom() : signedAt;
            SafeguardStatus status = command.status() != null ? command.status() : SafeguardStatus.ACTIVE;
            String jurisdiction = command.jurisdictionCountry() != null && !command.jurisdictionCountry().isBlank()
                    ? command.jurisdictionCountry()
                    : hub.jurisdictionCountry();

            Optional<SafeguardRecord> existing = safeguardRepository.findByTenantAndHub(
                    command.tenantId(), hub.hubId());
            UUID safeguardId = existing.map(SafeguardRecord::safeguardId).orElseGet(UUID::randomUUID);
            int nextVersion = existing.map(rec -> rec.version() + 1).orElse(1);

            SafeguardRecord record = new SafeguardRecord(
                    safeguardId,
                    command.tenantId(),
                    hub.hubId(),
                    jurisdiction,
                    command.mechanism(),
                    command.contractReference(),
                    status,
                    signedAt,
                    command.kvkkNotifiedAt(),
                    effectiveFrom,
                    command.expiresAt(),
                    now,
                    nextVersion);
            SafeguardRecord saved = safeguardRepository.save(record);
            enqueueSafeguardChanged(saved, "SafeguardRegistered");
            if (auditTrailService != null) {
                auditTrailService.recordLifecycleEvent(
                        saved.tenantId(),
                        null,
                        existing.isPresent() ? "SAFEGUARD_UPDATED" : "SAFEGUARD_CREATED",
                        "SAFEGUARD",
                        saved.safeguardId().toString(),
                        null,
                        null,
                        saved.updatedAt(),
                        "SUCCESS",
                        saved.hubId() + "|" + saved.mechanism().name() + "|" + saved.status().name()
                                + "|v" + saved.version(),
                        saved.safeguardId().toString());
            }
            return saved;
        }
    }

    public SafeguardRecord revokeSafeguard(TenantId tenantId, String hubId) {
        String normalizedHub = hubId == null ? "" : hubId.trim().toLowerCase(Locale.ROOT);
        Object lock = hubLocks.computeIfAbsent(
                tenantId.value().toLowerCase(Locale.ROOT) + ":" + normalizedHub,
                ignored -> new Object());
        synchronized (lock) {
            SafeguardRecord existing = requireForHub(tenantId, hubId);
            if (existing.status() == SafeguardStatus.REVOKED) {
                return existing;
            }
            SafeguardRecord saved = safeguardRepository.save(existing.revoke(clock.instant()));
            enqueueSafeguardChanged(saved, "SafeguardRevoked");
            if (auditTrailService != null) {
                auditTrailService.recordLifecycleEvent(
                        saved.tenantId(),
                        null,
                        "SAFEGUARD_UPDATED",
                        "SAFEGUARD",
                        saved.safeguardId().toString(),
                        null,
                        null,
                        saved.updatedAt(),
                        "SUCCESS",
                        saved.hubId() + "|" + saved.status().name() + "|v" + saved.version(),
                        saved.safeguardId().toString());
            }
            return saved;
        }
    }

    private void enqueueSafeguardChanged(SafeguardRecord saved, String eventType) {
        if (outboxRepository == null) {
            return;
        }
        String tenantValue = saved.tenantId().value();
        String wireStatus = saved.status() == SafeguardStatus.PENDING
                ? "PENDING_NOTIFICATION"
                : saved.status().name();
        UUID eventId = DeterministicEventId.forSafeguardChanged(
                tenantValue, saved.safeguardId(), saved.version(), wireStatus);
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "eventId", eventId, "eventType", eventType, "eventVersion", 1,
                "occurredAt", saved.updatedAt(), "tenantId", tenantValue,
                "safeguardId", saved.safeguardId(), "version", saved.version(),
                "hubId", saved.hubId(), "destinationCountry", saved.jurisdictionCountry(),
                "mechanism", saved.mechanism().name(), "status", wireStatus,
                "boardNotificationRef", saved.contractReference(),
                "effectiveFrom", saved.effectiveFrom(), "expiresAt", saved.expiresAt(),
                "updatedAt", saved.updatedAt());
        String key = tenantValue.toLowerCase(Locale.ROOT) + ":" + saved.hubId();
        String corr = OutboxSupport.currentRequestCorrelationId(saved.safeguardId().toString());
        OutboxSupport.enqueueEvent(outboxRepository, objectMapper, tenantValue, OutboxSupport.AGGREGATE_SAFEGUARD,
                saved.safeguardId(), saved.version(), null, eventId, eventType,
                safeguardChangedTopic, key, payload, corr, null, outboxMaxAttempts, saved.updatedAt());
    }

    public Optional<SafeguardRecord> findForHub(TenantId tenantId, String hubId) {
        return safeguardRepository.findByTenantAndHub(tenantId, hubId);
    }

    public SafeguardRecord requireForHub(TenantId tenantId, String hubId) {
        return safeguardRepository.findByTenantAndHub(tenantId, hubId)
                .orElseThrow(() -> new DomainException(
                        ErrorKind.NOT_FOUND,
                        "SAFEGUARD_NOT_FOUND",
                        "No safeguard record found for hub: " + hubId));
    }

    public List<SafeguardRecord> listForTenant(TenantId tenantId) {
        return safeguardRepository.findByTenant(tenantId);
    }

    public SafeguardAssessment evaluateHubSafeguard(TenantId tenantId, RoamingHub hub, Instant at) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(hub, "hub must not be null");
        Objects.requireNonNull(at, "at must not be null");
        Optional<SafeguardRecord> maybeRecord = safeguardRepository.findByTenantAndHub(tenantId, hub.hubId());
        if (maybeRecord.isEmpty()) {
            return new SafeguardAssessment(
                    null,
                    "SAFEGUARD_MISSING",
                    "No active KVKK safeguard registered for hub: " + hub.hubId());
        }
        SafeguardRecord record = maybeRecord.get();
        Optional<String> validityFailure = record.evaluateValidityFailure(at);
        if (validityFailure.isPresent()) {
            String code = validityFailure.get();
            return new SafeguardAssessment(
                    record,
                    code,
                    "Safeguard is invalid (" + code + ") for hub: " + hub.hubId());
        }
        if (record.mechanism() == SafeguardMechanism.EXPLICIT_INCIDENTAL_CONSENT) {
            return new SafeguardAssessment(
                    record,
                    "SAFEGUARD_UNAPPROVED",
                    "EXPLICIT_INCIDENTAL_CONSENT is not approved for ongoing roaming transfers");
        }
        if (hub.isCrossBorderFromTurkey() && record.mechanism() == SafeguardMechanism.DOMESTIC_TR) {
            return new SafeguardAssessment(
                    record,
                    "SAFEGUARD_UNAPPROVED",
                    "DOMESTIC_TR safeguard is not approved for cross-border hub: " + hub.hubId());
        }
        return new SafeguardAssessment(record, null, null);
    }

    public record SafeguardAssessment(
            SafeguardRecord safeguard,
            String failureCode,
            String failureDetail) {

        public boolean isValid() {
            return failureCode == null;
        }
    }

    public record RegisterSafeguardCommand(
            TenantId tenantId,
            String hubId,
            String jurisdictionCountry,
            SafeguardMechanism mechanism,
            String contractReference,
            SafeguardStatus status,
            Instant signedAt,
            Instant kvkkNotifiedAt,
            Instant effectiveFrom,
            Instant expiresAt) {
    }
}
