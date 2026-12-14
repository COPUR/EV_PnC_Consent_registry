package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.outbox.DeterministicEventId;
import com.evpnc.consent.registry.outbox.OutboxRepository;
import com.evpnc.consent.registry.outbox.OutboxSupport;
import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages asynchronous roaming-hub revocation propagation tasks, bounded retries, dead-lettering,
 * and configurable revocation SLA tracking (RC-REV-002).
 */
@Service
public class PropagationService {

    private static final int LOCK_STRIPES = 64;
    private static final String DEFAULT_PROPAGATION_TOPIC = "ev.consent.revocation-propagation.v1";
    private static final String DEFAULT_PNC_POOL_HUB_ID = "pnc-pool";
    private static final int DEFAULT_MAX_DISPATCH_BATCH = 50;
    private static final int DEFAULT_MAX_SLA_WINDOW = 1000;
    private static final double SLA_COMPLIANCE_TARGET_PCT = 99.0;

    private final PropagationRepository propagationRepository;
    private final PropagationDispatcher propagationDispatcher;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final List<String> roamingPartners;
    private final Duration revocationSla;
    private final int maxAttempts;
    private final Duration retryDelay;
    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final String propagationTopic;
    private final int outboxMaxAttempts;
    private final boolean pncPoolRemovalEnabled;
    private final String pncPoolHubId;
    private final int maxDispatchBatch;
    private final int maxSlaWindow;
    private final MeterRegistry meterRegistry;
    private final Object[] taskLockStripes = createStripes(LOCK_STRIPES);
    private final ConcurrentMap<TenantId, Object> enqueueLocks = new ConcurrentHashMap<>();

    public PropagationService(PropagationRepository pr, TenantScopeService ts, Clock c) {
        this(pr, new DefaultPropagationDispatcher(), ts, c);
    }

    public PropagationService(PropagationRepository pr, PropagationDispatcher d, TenantScopeService ts, Clock c) {
        this(pr, d, ts, c, "", PropagationTask.REVOCATION_SLA.toSeconds(), PropagationTask.DEFAULT_MAX_ATTEMPTS, 0L);
    }

    public PropagationService(PropagationRepository pr, PropagationDispatcher d, TenantScopeService ts, Clock c,
            String partners, long slaSec, int maxAtt, long retryMs) {
        this(pr, d, ts, c, partners, slaSec, maxAtt, retryMs,
                Optional.empty(), Optional.empty(), DEFAULT_PROPAGATION_TOPIC, 0);
    }

    public PropagationService(PropagationRepository pr, PropagationDispatcher d, TenantScopeService ts, Clock c,
            String partners, long slaSec, int maxAtt, long retryMs,
            Optional<OutboxRepository> outboxRepository, Optional<ObjectMapper> objectMapper,
            String propagationTopic, int outboxMaxAttempts) {
        this(pr, d, ts, c, partners, slaSec, maxAtt, retryMs, outboxRepository, objectMapper,
                propagationTopic, outboxMaxAttempts, true, DEFAULT_PNC_POOL_HUB_ID, DEFAULT_MAX_DISPATCH_BATCH);
    }

    public PropagationService(PropagationRepository pr, PropagationDispatcher d, TenantScopeService ts, Clock c,
            String partners, long slaSec, int maxAtt, long retryMs,
            Optional<OutboxRepository> outboxRepository, Optional<ObjectMapper> objectMapper,
            String propagationTopic, int outboxMaxAttempts,
            boolean pncPoolRemovalEnabled, String pncPoolHubId, int maxDispatchBatch) {
        this(pr, d, ts, c, partners, slaSec, maxAtt, retryMs, outboxRepository, objectMapper,
                propagationTopic, outboxMaxAttempts, pncPoolRemovalEnabled, pncPoolHubId, maxDispatchBatch,
                DEFAULT_MAX_SLA_WINDOW, null);
    }

    @Autowired
    public PropagationService(PropagationRepository pr, PropagationDispatcher d, TenantScopeService ts, Clock c,
            @Value("${registry.propagation.roaming-partners:}") String roamingPartnersConfig,
            @Value("${registry.propagation.revocation-sla-seconds:60}") long revocationSlaSeconds,
            @Value("${registry.propagation.max-attempts:3}") int maxAttempts,
            @Value("${registry.propagation.retry-delay-ms:0}") long retryDelayMs,
            Optional<OutboxRepository> outboxRepository, Optional<ObjectMapper> objectMapper,
            @Value("${registry.kafka.topics.revocation-propagation:ev.consent.revocation-propagation.v1}")
            String propagationTopic, @Value("${registry.outbox.max-attempts:0}") int outboxMaxAttempts,
            @Value("${registry.propagation.pnc-pool-removal-enabled:true}") boolean pncPoolRemovalEnabled,
            @Value("${registry.propagation.pnc-pool-hub-id:pnc-pool}") String pncPoolHubId,
            @Value("${registry.propagation.max-dispatch-batch:50}") int maxDispatchBatch,
            @Value("${registry.propagation.max-sla-window:1000}") int maxSlaWindow,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.propagationRepository = Objects.requireNonNull(pr, "propagationRepository");
        this.propagationDispatcher = Objects.requireNonNull(d, "propagationDispatcher");
        this.tenantScopeService = Objects.requireNonNull(ts, "tenantScopeService");
        this.clock = Objects.requireNonNull(c, "clock");
        if (revocationSlaSeconds < 1L) {
            throw new IllegalArgumentException("registry.propagation.revocation-sla-seconds must be >= 1");
        }
        if (maxAttempts < 1) { throw new IllegalArgumentException("registry.propagation.max-attempts must be >= 1"); }
        if (retryDelayMs < 0L) {
            throw new IllegalArgumentException("registry.propagation.retry-delay-ms must be >= 0");
        }
        this.roamingPartners = parseRoamingPartners(roamingPartnersConfig);
        this.revocationSla = Duration.ofSeconds(revocationSlaSeconds);
        this.maxAttempts = maxAttempts;
        this.retryDelay = Duration.ofMillis(retryDelayMs);
        this.outboxRepository = outboxRepository != null ? outboxRepository.orElse(null) : null;
        this.objectMapper = objectMapper != null ? objectMapper.orElseGet(ObjectMapper::new) : new ObjectMapper();
        this.propagationTopic = (propagationTopic == null || propagationTopic.isBlank())
                ? DEFAULT_PROPAGATION_TOPIC : propagationTopic.trim();
        this.outboxMaxAttempts = Math.max(0, outboxMaxAttempts);
        this.pncPoolRemovalEnabled = pncPoolRemovalEnabled;
        this.pncPoolHubId = (pncPoolHubId == null || pncPoolHubId.isBlank())
                ? DEFAULT_PNC_POOL_HUB_ID : pncPoolHubId.trim().toLowerCase(Locale.ROOT);
        this.maxDispatchBatch = Math.max(1, maxDispatchBatch);
        this.maxSlaWindow = Math.max(1, maxSlaWindow);
        this.meterRegistry = meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null;
    }

    public PropagationTask enqueueRevocation(EnqueueRevocationCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Instant createdAt = Objects.requireNonNull(command.revokedAt(), "revokedAt must not be null");
        String commandHub = normalizeHub(command.hubId());
        List<String> targetHubs = resolveTargetHubs(commandHub, command.purposeCode());
        String normalizedDriver = command.driverRef() == null ? "" : command.driverRef().trim();
        String normalizedPurpose = command.purposeCode() == null
                ? ""
                : command.purposeCode().trim().toUpperCase(Locale.ROOT);
        String normalizedCorrelation = (command.correlationId() == null || command.correlationId().isBlank())
                ? null
                : command.correlationId().trim();

        Object lock = enqueueLocks.computeIfAbsent(command.tenantId(), ignored -> new Object());
        synchronized (lock) {
            PropagationTask primaryTask = null;
            for (String targetHub : targetHubs) {
                Optional<PropagationTask> existing = propagationRepository.findByTenantAndGrantVersionAndHub(
                        command.tenantId(),
                        command.grantId(),
                        command.grantVersion(),
                        targetHub);
                PropagationTask resolved;
                if (existing.isPresent()) {
                    resolved = existing.get();
                } else {
                    Optional<PropagationTask> siblingMatch = (!roamingPartners.isEmpty()
                            && normalizedCorrelation != null)
                            ? propagationRepository.findBySiblingCorrelation(
                                    command.tenantId(),
                                    normalizedDriver,
                                    normalizedPurpose,
                                    targetHub,
                                    normalizedCorrelation)
                            : Optional.empty();
                    if (siblingMatch.isPresent()) {
                        resolved = siblingMatch.get();
                    } else {
                        PropagationTask task = new PropagationTask(
                                UUID.randomUUID(),
                                command.tenantId(),
                                command.grantId(),
                                command.revocationEventId(),
                                command.grantVersion(),
                                command.driverRef(),
                                targetHub,
                                command.purposeCode(),
                                command.reasonCode(),
                                PropagationStatus.PENDING,
                                0,
                                maxAttempts,
                                createdAt,
                                createdAt.plus(revocationSla),
                                null,
                                null,
                                null,
                                null,
                                normalizedCorrelation,
                                createdAt,
                                false,
                                null,
                                null,
                                null);
                        resolved = propagationRepository.save(task);
                    }
                }
                if (primaryTask == null || targetHub.equals(commandHub)) {
                    primaryTask = resolved;
                }
            }
            return primaryTask;
        }
    }

    public List<PropagationTask> listTasks(
            TenantId tenantId,
            PrincipalContext principal,
            String hubId,
            PropagationStatus status,
            UUID grantId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanManagePropagation(principal);
        String normalizedHub = (hubId == null || hubId.isBlank())
                ? null
                : normalizeHub(hubId);
        return propagationRepository.findByTenant(tenantId).stream()
                .filter(task -> normalizedHub == null || task.hubId().equals(normalizedHub))
                .filter(task -> status == null || task.status() == status)
                .filter(task -> grantId == null || task.grantId().equals(grantId))
                .toList();
    }

    public DispatchSummary dispatchPending(
            TenantId tenantId,
            PrincipalContext principal,
            String hubId) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanManagePropagation(principal);
        String normalizedHub = (hubId == null || hubId.isBlank())
                ? null
                : normalizeHub(hubId);

        List<PropagationTask> candidates = propagationRepository.findDispatchCandidates(
                tenantId, normalizedHub, clock.instant(), maxDispatchBatch);

        List<PropagationTask> updatedTasks = new ArrayList<>();
        int deliveredCount = 0;
        int retryableCount = 0;
        int deadLetterCount = 0;
        int escalatedCount = 0;

        for (PropagationTask candidate : candidates) {
            Object lock = taskLockStripes[Math.floorMod(candidate.taskId().hashCode(), LOCK_STRIPES)];
            synchronized (lock) {
                Optional<PropagationTask> latestOpt = propagationRepository.findByTenantAndId(
                        tenantId,
                        candidate.taskId());
                if (latestOpt.isEmpty() || !latestOpt.get().isActionable()) {
                    continue;
                }
                PropagationTask current = latestOpt.get();
                Instant attemptAt = clock.instant();
                if (current.nextAttemptAt() != null && attemptAt.isBefore(current.nextAttemptAt())) {
                    continue;
                }
                PropagationTask updated = attemptDispatch(current, attemptAt);
                propagationRepository.save(updated);
                enqueuePropagationEvent(updated, attemptAt);
                recordDispatchMetrics(updated, attemptAt);
                updatedTasks.add(updated);

                switch (updated.status()) {
                    case DELIVERED:
                        deliveredCount++;
                        break;
                    case FAILED_RETRYABLE:
                        retryableCount++;
                        break;
                    case ESCALATED:
                        escalatedCount++;
                        break;
                    case DEAD_LETTER:
                        deadLetterCount++;
                        break;
                    default:
                        break;
                }
            }
        }

        return new DispatchSummary(
                tenantId.value(),
                updatedTasks.size(),
                deliveredCount,
                retryableCount,
                deadLetterCount,
                escalatedCount,
                List.copyOf(updatedTasks));
    }

    public PropagationTask acknowledge(
            TenantId tenantId,
            PrincipalContext principal,
            UUID taskId,
            String ackReference) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanManagePropagation(principal);

        Object lock = taskLockStripes[Math.floorMod(taskId.hashCode(), LOCK_STRIPES)];
        synchronized (lock) {
            PropagationTask existing = propagationRepository.findByTenantAndId(tenantId, taskId)
                    .orElseThrow(() -> new DomainException(
                            ErrorKind.NOT_FOUND,
                            "PROPAGATION_TASK_NOT_FOUND",
                            "Propagation task not found in tenant scope: " + taskId));

            if (existing.status() == PropagationStatus.DEAD_LETTER) {
                throw new DomainException(
                        ErrorKind.CONFLICT,
                        "PROPAGATION_TASK_DEAD_LETTER",
                        "Dead-lettered propagation task cannot be acknowledged directly: " + taskId);
            }
            if (existing.status() == PropagationStatus.DELIVERED) {
                return existing;
            }
            String effectiveAck = (ackReference == null || ackReference.isBlank())
                    ? "manual-ack:" + existing.hubId() + ":" + existing.taskId()
                    : ackReference.trim();
            Instant ackAt = clock.instant();
            PropagationTask acked = propagationRepository.save(existing.markAcknowledged(ackAt, effectiveAck));
            enqueuePropagationEvent(acked, ackAt);
            return acked;
        }
    }

    private void enqueuePropagationEvent(PropagationTask task, Instant occurredAt) {
        if (outboxRepository == null) {
            return;
        }
        String tenantValue = task.tenantId().value();
        UUID eventId = DeterministicEventId.forRevocationPropagation(
                tenantValue, task.taskId(), task.attemptCount(), task.status().name());
        String corr = (task.correlationId() != null && !task.correlationId().isBlank()) ? task.correlationId().trim()
                : OutboxSupport.currentRequestCorrelationId(task.grantId().toString());
        String eventType = "RevocationPropagationStateChanged";
        Map<String, Object> payload = OutboxSupport.orderedMap(
                "eventId", eventId, "eventType", eventType, "eventVersion", 1, "occurredAt", occurredAt,
                "tenantId", tenantValue, "taskId", task.taskId(), "grantId", task.grantId(),
                "revocationEventId", task.revocationEventId(), "grantVersion", task.grantVersion(),
                "driverRef", task.driverRef(), "hubId", task.hubId(), "purposeCode", task.purposeCode(),
                "reasonCode", task.reasonCode(), "status", task.status().name(), "attemptCount", task.attemptCount(),
                "maxAttempts", task.maxAttempts(), "slaBreached", task.isSlaBreachedAt(occurredAt),
                "dueAt", task.dueAt(), "deliveredAt", task.deliveredAt(), "hubAckReference", task.hubAckReference(),
                "lastError", task.lastError(), "correlationId", corr);
        String key = tenantValue.toLowerCase(Locale.ROOT) + ":" + task.grantId().toString().toLowerCase(Locale.ROOT)
                + ":" + task.hubId().toLowerCase(Locale.ROOT);
        OutboxSupport.enqueueEvent(outboxRepository, objectMapper, tenantValue,
                OutboxSupport.AGGREGATE_PROPAGATION_TASK, task.taskId(), Math.max(1L, task.attemptCount() + 1L),
                task.driverRef(), eventId, eventType, propagationTopic, key, payload, corr, task.grantId(),
                outboxMaxAttempts, occurredAt);
    }

    private PropagationTask attemptDispatch(PropagationTask task, Instant attemptAt) {
        try {
            PropagationDispatcher.DispatchResult outcome = propagationDispatcher.dispatch(task);
            if (outcome != null && outcome.delivered()) {
                String ackRef = (outcome.ackReference() == null || outcome.ackReference().isBlank())
                        ? "hub-ack:" + task.hubId() + ":" + task.taskId()
                        : outcome.ackReference().trim();
                return task.markDispatchedSuccess(attemptAt, ackRef);
            }
            String errorDetail = outcome != null ? outcome.errorDetail() : "Empty dispatch result";
            return task.markDispatchFailed(attemptAt, errorDetail, retryDelay);
        } catch (RuntimeException ex) {
            String message = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            return task.markDispatchFailed(attemptAt, message, retryDelay);
        }
    }

    public SlaComplianceSummary slaSummary(TenantId tenantId, PrincipalContext principal) {
        tenantScopeService.assertPrincipalMatchesScope(tenantId, principal);
        assertCanManagePropagation(principal);
        Instant now = clock.instant();
        List<PropagationTask> tasks = propagationRepository.findRecentByTenant(tenantId, maxSlaWindow);
        int total = tasks.size();
        if (total == 0) {
            return new SlaComplianceSummary(tenantId.value(), 0, 0, 0, 0, 100.0, 0.0, true);
        }
        int delivered = 0;
        int withinSla = 0;
        int breached = 0;
        List<Double> latenciesSec = new ArrayList<>(total);
        for (PropagationTask task : tasks) {
            boolean isDelivered = task.status() == PropagationStatus.DELIVERED && task.deliveredAt() != null;
            boolean taskBreached = isDelivered
                    ? task.deliveredAt().isAfter(task.dueAt())
                    : task.isSlaBreachedAt(now);
            if (isDelivered) {
                delivered++;
                latenciesSec.add(Math.max(0.0,
                        Duration.between(task.createdAt(), task.deliveredAt()).toMillis() / 1000.0));
            } else {
                latenciesSec.add(Math.max(0.0,
                        Duration.between(task.createdAt(), now).toMillis() / 1000.0));
            }
            if (taskBreached) {
                breached++;
            } else {
                withinSla++;
            }
        }
        Collections.sort(latenciesSec);
        int p99Index = Math.min(total - 1, Math.max(0, (int) Math.ceil(0.99 * total) - 1));
        double p99Seconds = Math.round(latenciesSec.get(p99Index) * 100.0) / 100.0;
        double compliancePct = Math.round(((double) withinSla * 10000.0) / total) / 100.0;
        boolean meetsTarget = compliancePct >= SLA_COMPLIANCE_TARGET_PCT
                && p99Seconds <= revocationSla.toSeconds();
        return new SlaComplianceSummary(
                tenantId.value(),
                total,
                delivered,
                withinSla,
                breached,
                compliancePct,
                p99Seconds,
                meetsTarget);
    }

    private void recordDispatchMetrics(PropagationTask task, Instant attemptAt) {
        if (meterRegistry == null) {
            return;
        }
        meterRegistry.counter("evpnc.propagation.dispatch.attempts",
                "hubId", task.hubId(),
                "status", task.status().name()).increment();
        if (task.isSlaBreachedAt(attemptAt)) {
            meterRegistry.counter("evpnc.propagation.sla.breached",
                    "hubId", task.hubId()).increment();
        }
    }

    private List<String> resolveTargetHubs(String commandHub, String purposeCode) {
        Set<String> ordered = new LinkedHashSet<>();
        ordered.add(commandHub);
        if (!roamingPartners.isEmpty()) {
            ordered.addAll(roamingPartners);
        }
        if (pncPoolRemovalEnabled && isPncCertificatePurpose(purposeCode)) {
            ordered.add(pncPoolHubId);
        }
        return List.copyOf(ordered);
    }

    private static boolean isPncCertificatePurpose(String purposeCode) {
        if (purposeCode == null || purposeCode.isBlank()) {
            return false;
        }
        String normalized = purposeCode.trim().toUpperCase(Locale.ROOT);
        return "PNC_CERTIFICATE_PROVISIONING".equals(normalized) || normalized.startsWith("PNC_");
    }

    private static Object[] createStripes(int count) {
        Object[] stripes = new Object[count];
        for (int i = 0; i < count; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    private static List<String> parseRoamingPartners(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Set<String> parsed = new LinkedHashSet<>();
        for (String token : raw.split(",")) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                parsed.add(trimmed);
            }
        }
        return List.copyOf(parsed);
    }

    private static String normalizeHub(String hubId) {
        if (hubId == null || hubId.isBlank()) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "HUB_ID_MISSING", "hubId must not be blank");
        }
        return hubId.trim().toLowerCase(Locale.ROOT);
    }

    private static void assertCanManagePropagation(PrincipalContext principal) {
        if (principal.role() == PrincipalRole.DRIVER) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "ROLE_NOT_AUTHORIZED",
                    "Driver principals cannot view or dispatch roaming propagation tasks");
        }
    }

    public record SlaComplianceSummary(
            String tenantId,
            int totalTasks,
            int deliveredCount,
            int withinSlaCount,
            int breachedCount,
            double compliancePct,
            double p99LatencySeconds,
            boolean meets99PctTarget) {
    }

    public record EnqueueRevocationCommand(
            TenantId tenantId,
            UUID grantId,
            UUID revocationEventId,
            int grantVersion,
            String driverRef,
            String hubId,
            String purposeCode,
            String reasonCode,
            Instant revokedAt,
            String correlationId) {
    }

    public record DispatchSummary(
            String tenantId,
            int processedCount,
            int deliveredCount,
            int retryableFailureCount,
            int deadLetterCount,
            int escalatedCount,
            List<PropagationTask> tasks) {

        public DispatchSummary(
                String tenantId,
                int processedCount,
                int deliveredCount,
                int retryableFailureCount,
                int deadLetterCount,
                List<PropagationTask> tasks) {
            this(
                    tenantId,
                    processedCount,
                    deliveredCount,
                    retryableFailureCount,
                    deadLetterCount,
                    0,
                    tasks);
        }
    }
}
