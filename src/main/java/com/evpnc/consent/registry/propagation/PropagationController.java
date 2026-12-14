package com.evpnc.consent.registry.propagation;

import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant-isolated REST API for inspecting, dispatching, and acknowledging roaming-hub revocation
 * propagation tasks (RC-REV-002).
 */
@RestController
@RequestMapping({"/v1/propagation", "/api/v1/propagation"})
public class PropagationController {

    private final PropagationService propagationService;
    private final TenantRequestResolver tenantRequestResolver;
    private final Clock clock;

    public PropagationController(
            PropagationService propagationService,
            TenantRequestResolver tenantRequestResolver,
            Clock clock) {
        this.propagationService = Objects.requireNonNull(
                propagationService,
                "propagationService must not be null");
        this.tenantRequestResolver = Objects.requireNonNull(
                tenantRequestResolver,
                "tenantRequestResolver must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @GetMapping("/tasks")
    public ResponseEntity<List<PropagationTaskResponse>> listTasks(
            @RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String hubId,
            @RequestParam(required = false) PropagationStatus status,
            @RequestParam(required = false) UUID grantId) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        Instant now = clock.instant();
        List<PropagationTaskResponse> tasks = propagationService
                .listTasks(scope.tenantId(), scope.principal(), hubId, status, grantId)
                .stream()
                .map(task -> PropagationTaskResponse.from(task, now))
                .toList();
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(tasks);
    }

    @PostMapping("/dispatch")
    public ResponseEntity<DispatchResponse> dispatchPending(
            @RequestHeader HttpHeaders headers,
            @RequestBody(required = false) DispatchRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String hubId = request != null ? request.hubId() : null;
        PropagationService.DispatchSummary summary = propagationService.dispatchPending(
                scope.tenantId(),
                scope.principal(),
                hubId);
        Instant now = clock.instant();
        List<PropagationTaskResponse> taskResponses = summary.tasks().stream()
                .map(task -> PropagationTaskResponse.from(task, now))
                .toList();
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(new DispatchResponse(
                        summary.tenantId(),
                        summary.processedCount(),
                        summary.deliveredCount(),
                        summary.retryableFailureCount(),
                        summary.deadLetterCount(),
                        summary.escalatedCount(),
                        taskResponses));
    }

    @PostMapping("/tasks/{taskId}/ack")
    public ResponseEntity<PropagationTaskResponse> acknowledgeTask(
            @RequestHeader HttpHeaders headers,
            @PathVariable UUID taskId,
            @RequestBody(required = false) AckRequest request) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        String ackRef = request != null ? request.ackReference() : null;
        PropagationTask acked = propagationService.acknowledge(
                scope.tenantId(),
                scope.principal(),
                taskId,
                ackRef);
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(PropagationTaskResponse.from(acked, clock.instant()));
    }

    @GetMapping("/sla-summary")
    public ResponseEntity<PropagationService.SlaComplianceSummary> slaSummary(
            @RequestHeader HttpHeaders headers) {
        TenantRequestScope scope = tenantRequestResolver.resolve(headers);
        PropagationService.SlaComplianceSummary summary = propagationService.slaSummary(
                scope.tenantId(),
                scope.principal());
        return ResponseEntity.ok()
                .header(TenantRequestResolver.HEADER_CORRELATION_ID, scope.correlationId())
                .body(summary);
    }

    public record DispatchRequest(String hubId) {
    }

    public record AckRequest(String ackReference) {
    }

    public record DispatchResponse(
            String tenantId,
            int processedCount,
            int deliveredCount,
            int retryableFailureCount,
            int deadLetterCount,
            int escalatedCount,
            List<PropagationTaskResponse> tasks) {
    }

    public record PropagationTaskResponse(
            UUID taskId,
            String tenantId,
            UUID grantId,
            UUID revocationEventId,
            int grantVersion,
            String driverRef,
            String hubId,
            String purposeCode,
            String reasonCode,
            PropagationStatus status,
            int attemptCount,
            int maxAttempts,
            Instant createdAt,
            Instant dueAt,
            boolean slaBreached,
            Instant lastAttemptAt,
            Instant deliveredAt,
            String lastError,
            String hubAckReference,
            String correlationId,
            Instant updatedAt,
            boolean escalated,
            Instant escalatedAt,
            String escalationReason,
            Instant nextAttemptAt) {

        static PropagationTaskResponse from(PropagationTask task, Instant now) {
            return new PropagationTaskResponse(
                    task.taskId(),
                    task.tenantId().value(),
                    task.grantId(),
                    task.revocationEventId(),
                    task.grantVersion(),
                    task.driverRef(),
                    task.hubId(),
                    task.purposeCode(),
                    task.reasonCode(),
                    task.status(),
                    task.attemptCount(),
                    task.maxAttempts(),
                    task.createdAt(),
                    task.dueAt(),
                    task.isSlaBreachedAt(now),
                    task.lastAttemptAt(),
                    task.deliveredAt(),
                    task.lastError(),
                    task.hubAckReference(),
                    task.correlationId(),
                    task.updatedAt(),
                    task.escalated(),
                    task.escalatedAt(),
                    task.escalationReason(),
                    task.nextAttemptAt());
        }
    }
}
