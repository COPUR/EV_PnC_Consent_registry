package com.evpnc.consent.registry.propagation;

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
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Manages asynchronous roaming-hub revocation propagation tasks, bounded retries, dead-lettering,
 * and 15-minute SLA tracking (RC-REV-002).
 */
@Service
public class PropagationService {

    private final PropagationRepository propagationRepository;
    private final PropagationDispatcher propagationDispatcher;
    private final TenantScopeService tenantScopeService;
    private final Clock clock;
    private final ConcurrentMap<UUID, Object> taskLocks = new ConcurrentHashMap<>();

    public PropagationService(
            PropagationRepository propagationRepository,
            TenantScopeService tenantScopeService,
            Clock clock) {
        this(propagationRepository, new DefaultPropagationDispatcher(), tenantScopeService, clock);
    }

    @Autowired
    public PropagationService(
            PropagationRepository propagationRepository,
            PropagationDispatcher propagationDispatcher,
            TenantScopeService tenantScopeService,
            Clock clock) {
        this.propagationRepository = Objects.requireNonNull(
                propagationRepository,
                "propagationRepository must not be null");
        this.propagationDispatcher = Objects.requireNonNull(
                propagationDispatcher,
                "propagationDispatcher must not be null");
        this.tenantScopeService = Objects.requireNonNull(
                tenantScopeService,
                "tenantScopeService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public PropagationTask enqueueRevocation(EnqueueRevocationCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        Optional<PropagationTask> existing = propagationRepository.findByTenantAndGrantVersion(
                command.tenantId(),
                command.grantId(),
                command.grantVersion());
        if (existing.isPresent()) {
            return existing.get();
        }
        Instant createdAt = Objects.requireNonNull(command.revokedAt(), "revokedAt must not be null");
        PropagationTask task = new PropagationTask(
                UUID.randomUUID(),
                command.tenantId(),
                command.grantId(),
                command.revocationEventId(),
                command.grantVersion(),
                command.driverRef(),
                command.hubId(),
                command.purposeCode(),
                command.reasonCode(),
                PropagationStatus.PENDING,
                0,
                PropagationTask.DEFAULT_MAX_ATTEMPTS,
                createdAt,
                createdAt.plus(PropagationTask.REVOCATION_SLA),
                null,
                null,
                null,
                null,
                command.correlationId(),
                createdAt);
        return propagationRepository.save(task);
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
                : hubId.trim().toLowerCase(Locale.ROOT);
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
                : hubId.trim().toLowerCase(Locale.ROOT);

        List<PropagationTask> candidates = propagationRepository.findByTenant(tenantId).stream()
                .filter(PropagationTask::isActionable)
                .filter(task -> normalizedHub == null || task.hubId().equals(normalizedHub))
                .toList();

        List<PropagationTask> updatedTasks = new ArrayList<>();
        int deliveredCount = 0;
        int retryableCount = 0;
        int deadLetterCount = 0;

        for (PropagationTask candidate : candidates) {
            Object lock = taskLocks.computeIfAbsent(candidate.taskId(), ignored -> new Object());
            synchronized (lock) {
                Optional<PropagationTask> latestOpt = propagationRepository.findByTenantAndId(
                        tenantId,
                        candidate.taskId());
                if (latestOpt.isEmpty() || !latestOpt.get().isActionable()) {
                    continue;
                }
                PropagationTask current = latestOpt.get();
                Instant attemptAt = clock.instant();
                PropagationTask updated = attemptDispatch(current, attemptAt);
                propagationRepository.save(updated);
                updatedTasks.add(updated);

                switch (updated.status()) {
                    case DELIVERED:
                        deliveredCount++;
                        break;
                    case FAILED_RETRYABLE:
                        retryableCount++;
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

        Object lock = taskLocks.computeIfAbsent(taskId, ignored -> new Object());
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
            return propagationRepository.save(existing.markAcknowledged(clock.instant(), effectiveAck));
        }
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
            return task.markDispatchFailed(attemptAt, errorDetail);
        } catch (RuntimeException ex) {
            String message = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            return task.markDispatchFailed(attemptAt, message);
        }
    }

    private static void assertCanManagePropagation(PrincipalContext principal) {
        if (principal.role() == PrincipalRole.DRIVER) {
            throw new DomainException(
                    ErrorKind.FORBIDDEN,
                    "ROLE_NOT_AUTHORIZED",
                    "Driver principals cannot view or dispatch roaming propagation tasks");
        }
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
            List<PropagationTask> tasks) {
    }
}
