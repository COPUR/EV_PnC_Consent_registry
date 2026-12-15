package com.evpnc.consent.registry.safeguards;

import com.evpnc.consent.registry.audit.AuditTrailService;
import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.catalogue.RoamingHub;
import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.persistence.TenantSchemaExecutor;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.TenantId;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages tenant-scoped KVKK cross-border safeguard registrations, alert evaluation,
 * Board notification updates, and status transitions (RC-LEGAL-001..003).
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
    private final TenantSchemaExecutor schemaExecutor;
    private final boolean alertsEnabled;
    private final boolean notifyEnabled;
    private final int notificationBusinessDays;
    private final int dueSoonBusinessDays;
    private final int expiryWarningDays;
    private final int maxAlertWindow;
    private final Set<LocalDate> extraHolidays;
    private final Counter alertEvaluatedCounter;
    private final Counter notifiedCounter;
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

    public SafeguardService(
            SafeguardRepository safeguardRepository,
            CatalogueService catalogueService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<AuditTrailService> auditTrailService,
            String safeguardChangedTopic,
            int outboxMaxAttempts) {
        this(safeguardRepository, catalogueService, clock, outboxRepository, objectMapper,
                auditTrailService, Optional.empty(), safeguardChangedTopic, outboxMaxAttempts,
                true, true, 5, 2, 30, 200);
    }

    public SafeguardService(
            SafeguardRepository safeguardRepository,
            CatalogueService catalogueService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<AuditTrailService> auditTrailService,
            Optional<MeterRegistry> meterRegistry,
            String safeguardChangedTopic,
            int outboxMaxAttempts,
            boolean alertsEnabled,
            boolean notifyEnabled,
            int notificationBusinessDays,
            int dueSoonBusinessDays,
            int expiryWarningDays,
            int maxAlertWindow) {
        this(safeguardRepository, catalogueService, clock, outboxRepository, objectMapper,
                auditTrailService, meterRegistry, safeguardChangedTopic, outboxMaxAttempts,
                alertsEnabled, notifyEnabled, notificationBusinessDays, dueSoonBusinessDays,
                expiryWarningDays, maxAlertWindow, "");
    }

    public SafeguardService(
            SafeguardRepository safeguardRepository,
            CatalogueService catalogueService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<AuditTrailService> auditTrailService,
            Optional<MeterRegistry> meterRegistry,
            String safeguardChangedTopic,
            int outboxMaxAttempts,
            boolean alertsEnabled,
            boolean notifyEnabled,
            int notificationBusinessDays,
            int dueSoonBusinessDays,
            int expiryWarningDays,
            int maxAlertWindow,
            String extraHolidaysCsv) {
        this(safeguardRepository, catalogueService, clock, outboxRepository, objectMapper,
                auditTrailService, meterRegistry, Optional.empty(), safeguardChangedTopic,
                outboxMaxAttempts, alertsEnabled, notifyEnabled, notificationBusinessDays,
                dueSoonBusinessDays, expiryWarningDays, maxAlertWindow, extraHolidaysCsv);
    }

    @Autowired
    public SafeguardService(
            SafeguardRepository safeguardRepository,
            CatalogueService catalogueService,
            Clock clock,
            Optional<OutboxRepository> outboxRepository,
            Optional<ObjectMapper> objectMapper,
            Optional<AuditTrailService> auditTrailService,
            Optional<MeterRegistry> meterRegistry,
            Optional<TenantSchemaExecutor> schemaExecutor,
            @Value("${registry.kafka.topics.safeguard-changed:ev.consent.safeguard-changed.v1}")
            String safeguardChangedTopic,
            @Value("${registry.outbox.max-attempts:0}") int outboxMaxAttempts,
            @Value("${registry.safeguard.alerts-enabled:true}") boolean alertsEnabled,
            @Value("${registry.safeguard.notify-enabled:true}") boolean notifyEnabled,
            @Value("${registry.safeguard.notification-business-days:5}") int notificationBusinessDays,
            @Value("${registry.safeguard.due-soon-business-days:2}") int dueSoonBusinessDays,
            @Value("${registry.safeguard.expiry-warning-days:30}") int expiryWarningDays,
            @Value("${registry.safeguard.max-alert-window:200}") int maxAlertWindow,
            @Value("${registry.safeguard.extra-holidays:}") String extraHolidaysCsv) {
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
        this.schemaExecutor = schemaExecutor != null ? schemaExecutor.orElse(null) : null;
        this.safeguardChangedTopic = (safeguardChangedTopic == null || safeguardChangedTopic.isBlank())
                ? DEFAULT_SAFEGUARD_CHANGED_TOPIC : safeguardChangedTopic.trim();
        this.outboxMaxAttempts = Math.max(0, outboxMaxAttempts);
        this.alertsEnabled = alertsEnabled;
        this.notifyEnabled = notifyEnabled;
        this.notificationBusinessDays = Math.max(1, notificationBusinessDays);
        this.dueSoonBusinessDays = Math.max(0, dueSoonBusinessDays);
        this.expiryWarningDays = Math.max(1, expiryWarningDays);
        this.maxAlertWindow = Math.max(1, maxAlertWindow);
        this.extraHolidays = parseHolidays(extraHolidaysCsv);
        this.alertEvaluatedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.safeguard.alert.evaluated").register(meterRegistry.get())
                : null;
        this.notifiedCounter = (meterRegistry != null && meterRegistry.isPresent())
                ? Counter.builder("consent.safeguard.notified").register(meterRegistry.get())
                : null;
    }

    public SafeguardRecord registerSafeguard(RegisterSafeguardCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        RoamingHub hub = catalogueService.requireActiveHub(command.tenantId(), command.hubId());
        return executeWithTenantWriteLock(command.tenantId(), hub.hubId(), () -> {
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
            String preservedBoardRef = existing.map(SafeguardRecord::boardNotificationReference).orElse(null);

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
                    preservedBoardRef,
                    effectiveFrom,
                    command.expiresAt(),
                    now,
                    nextVersion);
            SafeguardRecord saved = safeguardRepository.save(record);
            enqueueSafeguardChanged(saved, "SafeguardRegistered");
            recordAuditEvent(
                    saved,
                    existing.isPresent() ? "SAFEGUARD_UPDATED" : "SAFEGUARD_CREATED",
                    saved.hubId() + "|" + saved.mechanism().name() + "|" + saved.status().name()
                            + "|v" + saved.version());
            return saved;
        });
    }

    public SafeguardRecord revokeSafeguard(TenantId tenantId, String hubId) {
        String normalizedHub = hubId == null ? "" : hubId.trim().toLowerCase(Locale.ROOT);
        return executeWithTenantWriteLock(tenantId, normalizedHub, () -> {
            SafeguardRecord existing = requireForHub(tenantId, hubId);
            if (existing.status() == SafeguardStatus.REVOKED) {
                return existing;
            }
            SafeguardRecord saved = safeguardRepository.save(existing.revoke(clock.instant()));
            enqueueSafeguardChanged(saved, "SafeguardRevoked");
            recordAuditEvent(
                    saved,
                    "SAFEGUARD_UPDATED",
                    saved.hubId() + "|" + saved.status().name() + "|v" + saved.version());
            return saved;
        });
    }

    @Transactional
    public SafeguardRecord notifyBoardFiling(
            TenantId tenantId,
            String hubId,
            Instant kvkkNotifiedAt,
            String boardNotificationReference,
            String idempotencyKey) {
        if (!notifyEnabled) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "SAFEGUARD_NOTIFY_DISABLED",
                    "KVKK Board safeguard notification is disabled by configuration");
        }
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Instant now = clock.instant();
        SafeguardRepository.NotifyResult result = safeguardRepository.notifyBoardFiling(
                new SafeguardRepository.NotifyCommand(
                        tenantId,
                        hubId,
                        kvkkNotifiedAt,
                        boardNotificationReference,
                        now,
                        idempotencyKey));
        SafeguardRecord saved = result.record();
        if (result.newlyNotified()) {
            enqueueSafeguardChanged(saved, "SafeguardNotified");
            recordAuditEvent(
                    saved,
                    "SAFEGUARD_NOTIFIED",
                    saved.hubId() + "|" + saved.mechanism().name() + "|notified="
                            + saved.kvkkNotifiedAt() + "|v" + saved.version());
            if (notifiedCounter != null) {
                notifiedCounter.increment();
            }
        }
        return saved;
    }

    public SafeguardAlertReport evaluateAlerts(TenantId tenantId, Instant asOf, Integer limit) {
        if (!alertsEnabled) {
            throw new DomainException(
                    ErrorKind.CONFLICT,
                    "SAFEGUARD_ALERTS_DISABLED",
                    "KVKK safeguard alert evaluation is disabled by configuration");
        }
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Instant effectiveAsOf = asOf != null ? asOf : clock.instant();
        int boundedLimit = limit == null
                ? maxAlertWindow
                : Math.min(Math.max(1, limit), maxAlertWindow);
        Instant expiryHorizon = effectiveAsOf.plus(expiryWarningDays, ChronoUnit.DAYS);
        Instant dueSoonHorizon = SafeguardRecord.addBusinessDays(
                effectiveAsOf, dueSoonBusinessDays, extraHolidays);
        List<SafeguardRecord> records = safeguardRepository.findAlertCandidates(
                tenantId, expiryHorizon, boundedLimit);

        AlertEvaluationTotals totals = new AlertEvaluationTotals();
        for (SafeguardRecord record : records) {
            if (record.status() != SafeguardStatus.REVOKED) {
                evaluateRecordAlerts(record, effectiveAsOf, expiryHorizon, dueSoonHorizon, totals);
            }
        }
        if (alertEvaluatedCounter != null) {
            alertEvaluatedCounter.increment();
        }
        return new SafeguardAlertReport(
                tenantId.value(),
                effectiveAsOf,
                records.size(),
                totals.overdueCount,
                totals.dueSoonCount,
                totals.expiringSoonCount,
                totals.expiredCount,
                List.copyOf(totals.alerts));
    }

    private void evaluateRecordAlerts(
            SafeguardRecord record,
            Instant effectiveAsOf,
            Instant expiryHorizon,
            Instant dueSoonHorizon,
            AlertEvaluationTotals totals) {
        Instant deadline = record.notificationDeadline(notificationBusinessDays, extraHolidays);
        boolean expired = record.status() == SafeguardStatus.EXPIRED
                || (record.expiresAt() != null && !effectiveAsOf.isBefore(record.expiresAt()));
        if (expired) {
            totals.expiredCount++;
            totals.alerts.add(alertItem(
                    record, "SAFEGUARD_EXPIRED", "CRITICAL", deadline,
                    "Safeguard expired for hub " + record.hubId()));
        } else if (record.expiresAt() != null && !record.expiresAt().isAfter(expiryHorizon)) {
            totals.expiringSoonCount++;
            totals.alerts.add(alertItem(
                    record, "SAFEGUARD_EXPIRING_SOON", "WARNING", deadline,
                    "Safeguard expires within " + expiryWarningDays + " days for hub " + record.hubId()));
        }

        if (expired
                || record.mechanism() != SafeguardMechanism.KVKK_STANDARD_CONTRACT
                || record.kvkkNotifiedAt() != null) {
            return;
        }
        if (effectiveAsOf.isAfter(deadline)) {
            totals.overdueCount++;
            totals.alerts.add(alertItem(
                    record, "NOTIFICATION_OVERDUE", "CRITICAL", deadline,
                    "KVKK Board notification exceeded " + notificationBusinessDays
                            + "-business-day deadline for hub " + record.hubId()));
        } else if (!deadline.isAfter(dueSoonHorizon)) {
            totals.dueSoonCount++;
            totals.alerts.add(alertItem(
                    record, "NOTIFICATION_DUE_SOON", "WARNING", deadline,
                    "KVKK Board notification due within " + dueSoonBusinessDays
                            + " business days for hub " + record.hubId()));
        }
    }

    private static SafeguardAlertItem alertItem(
            SafeguardRecord record,
            String alertType,
            String severity,
            Instant deadline,
            String message) {
        return new SafeguardAlertItem(
                record.safeguardId(),
                record.hubId(),
                record.mechanism(),
                record.status(),
                alertType,
                severity,
                deadline,
                record.kvkkNotifiedAt(),
                record.expiresAt(),
                message);
    }

    private <T> T executeWithTenantWriteLock(TenantId tenantId, String hubId, Supplier<T> action) {
        Object jvmLock = hubLocks.computeIfAbsent(
                tenantId.value().toLowerCase(Locale.ROOT) + ":" + hubId,
                ignored -> new Object());
        synchronized (jvmLock) {
            if (schemaExecutor != null) {
                return schemaExecutor.executeInTenantSchemaLocked(
                        tenantId, JdbcSafeguardRepository.LOCK_SCOPE_WRITE, action);
            }
            return action.get();
        }
    }

    private void recordAuditEvent(SafeguardRecord saved, String eventType, String canonicalPayload) {
        if (auditTrailService != null) {
            auditTrailService.recordLifecycleEvent(
                    saved.tenantId(),
                    null,
                    eventType,
                    "SAFEGUARD",
                    saved.safeguardId().toString(),
                    null,
                    null,
                    saved.updatedAt(),
                    "SUCCESS",
                    canonicalPayload,
                    saved.safeguardId().toString());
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
        String boardRef = saved.boardNotificationReference() != null
                ? saved.boardNotificationReference()
                : saved.contractReference();
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "eventId", eventId, "eventType", eventType, "eventVersion", 1,
                "occurredAt", saved.updatedAt(), "tenantId", tenantValue,
                "safeguardId", saved.safeguardId(), "version", saved.version(),
                "hubId", saved.hubId(), "destinationCountry", saved.jurisdictionCountry(),
                "mechanism", saved.mechanism().name(), "status", wireStatus,
                "boardNotificationRef", boardRef,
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
        Optional<String> validityFailure = record.evaluateValidityFailure(
                at, notificationBusinessDays, extraHolidays);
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

    private static Set<LocalDate> parseHolidays(String extraHolidaysCsv) {
        if (extraHolidaysCsv == null || extraHolidaysCsv.isBlank()) {
            return Set.of();
        }
        Set<LocalDate> holidays = new HashSet<>();
        for (String token : extraHolidaysCsv.split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                holidays.add(LocalDate.parse(trimmed));
            }
        }
        return Collections.unmodifiableSet(holidays);
    }

    private static final class AlertEvaluationTotals {
        private final List<SafeguardAlertItem> alerts = new ArrayList<>();
        private int overdueCount;
        private int dueSoonCount;
        private int expiringSoonCount;
        private int expiredCount;
    }

    public record SafeguardAssessment(
            SafeguardRecord safeguard,
            String failureCode,
            String failureDetail) {

        public boolean isValid() {
            return failureCode == null;
        }
    }

    public record SafeguardAlertItem(
            UUID safeguardId,
            String hubId,
            SafeguardMechanism mechanism,
            SafeguardStatus status,
            String alertType,
            String severity,
            Instant notificationDeadline,
            Instant kvkkNotifiedAt,
            Instant expiresAt,
            String message) {
    }

    public record SafeguardAlertReport(
            String tenantId,
            Instant asOf,
            int totalEvaluated,
            int overdueCount,
            int dueSoonCount,
            int expiringSoonCount,
            int expiredCount,
            List<SafeguardAlertItem> alerts) {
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
