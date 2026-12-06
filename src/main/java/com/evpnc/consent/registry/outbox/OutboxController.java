package com.evpnc.consent.registry.outbox;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantRequestResolver;
import com.evpnc.consent.registry.tenancy.TenantRequestScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Tenant-isolated operator API for inspecting outbox state and controlling the Kafka relay. */
@RestController
@RequestMapping({"/v1/outbox", "/api/v1/outbox"})
public class OutboxController {

    private final OutboxRelayService outboxRelayService;
    private final TenantRequestResolver tenantRequestResolver;

    public OutboxController(OutboxRelayService outboxRelayService, TenantRequestResolver tenantRequestResolver) {
        this.outboxRelayService = Objects.requireNonNull(outboxRelayService, "outboxRelayService");
        this.tenantRequestResolver = Objects.requireNonNull(tenantRequestResolver, "tenantRequestResolver");
    }
    @GetMapping("/events")
    public ResponseEntity<List<OutboxEventResponse>> listEvents(@RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String topic, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID aggregateId, @RequestParam(required = false) String driverRef,
            @RequestParam(defaultValue = "50") int limit) {
        TenantRequestScope s = resolveOperatorScope(headers);
        if (limit < 1) { throw new DomainException(ErrorKind.BAD_REQUEST, "INVALID_LIMIT", "limit must be >= 1"); }
        return ok(s, outboxRelayService.findEvents(s.tenantId().value(), topic, parseStatuses(status),
                aggregateId, driverRef, limit).stream().map(OutboxEventResponse::from).toList());
    }
    @GetMapping("/status")
    public ResponseEntity<OutboxRelayService.OutboxRelayStatusView> getStatus(@RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String driverRef, @RequestParam(required = false) UUID aggregateId) {
        TenantRequestScope s = resolveOperatorScope(headers);
        return ok(s, outboxRelayService.getStatus(s.tenantId().value(), aggregateId, driverRef));
    }
    @PostMapping("/relay/pause")
    public ResponseEntity<OutboxRelayService.OutboxRelayStatusView> pauseRelay(@RequestHeader HttpHeaders headers) {
        TenantRequestScope s = resolveOperatorScope(headers);
        return ok(s, outboxRelayService.pause(s.tenantId().value()));
    }
    @PostMapping("/relay/resume")
    public ResponseEntity<OutboxRelayService.OutboxRelayStatusView> resumeRelay(@RequestHeader HttpHeaders headers) {
        TenantRequestScope s = resolveOperatorScope(headers);
        return ok(s, outboxRelayService.resume(s.tenantId().value()));
    }
    @PostMapping({"/relay/flush", "/relay/run-once"})
    public ResponseEntity<OutboxFlushResponse> flushRelay(
            @RequestHeader HttpHeaders headers, @RequestBody(required = false) FlushRequest request) {
        TenantRequestScope s = resolveOperatorScope(headers);
        Integer max = request != null ? request.maxEvents() : null;
        if (max != null && max < 1) {
            throw new DomainException(ErrorKind.BAD_REQUEST, "INVALID_MAX_EVENTS", "maxEvents must be >= 1");
        }
        return ok(s, OutboxFlushResponse.from(outboxRelayService.flush(s.tenantId().value(), max)));
    }
    @PostMapping("/relay/restart")
    public ResponseEntity<OutboxRestartResponse> restartRelay(
            @RequestHeader HttpHeaders headers, @RequestBody(required = false) RestartRequest request) {
        TenantRequestScope s = resolveOperatorScope(headers);
        boolean flush = request == null || request.flushImmediately() == null || request.flushImmediately();
        return ok(s, OutboxRestartResponse.from(outboxRelayService.restart(s.tenantId().value(), flush)));
    }

    private TenantRequestScope resolveOperatorScope(HttpHeaders headers) {
        TenantRequestScope s = tenantRequestResolver.resolve(headers);
        if (s.principal().role() == PrincipalRole.DRIVER) {
            throw new DomainException(ErrorKind.FORBIDDEN, "ROLE_NOT_AUTHORIZED",
                    "Driver principals cannot view or control the transactional outbox");
        }
        return s;
    }
    private static <T> ResponseEntity<T> ok(TenantRequestScope s, T body) {
        return ResponseEntity.ok().header(TenantRequestResolver.HEADER_CORRELATION_ID, s.correlationId()).body(body);
    }
    private static List<OutboxStatus> parseStatuses(String raw) {
        if (raw == null || raw.isBlank()) { return List.of(); }
        List<OutboxStatus> parsed = new ArrayList<>();
        for (String tok : raw.split(",")) { if (!tok.isBlank()) { parsed.add(OutboxStatus.parseFilterStatus(tok)); } }
        return List.copyOf(parsed);
    }
    public record FlushRequest(Integer maxEvents) { }
    public record RestartRequest(Boolean flushImmediately) { }
    public record OutboxEventResponse(UUID outboxId, long sequenceNo, String producerService, String tenantId,
            String aggregateType, UUID aggregateId, long aggregateVersion, String driverRef, UUID eventId,
            String eventType, String topic, String partitionKey, String correlationId, OutboxStatus status,
            int attempts, int maxAttempts, Instant nextAttemptAt, Instant claimedAt, Instant publishedAt,
            Integer kafkaPartition, Long kafkaOffset, String lastError, Instant createdAt, Instant updatedAt) {
        static OutboxEventResponse from(OutboxEvent e) {
            return new OutboxEventResponse(e.outboxId(), e.sequenceNo(), e.producerService(), e.tenantId(),
                    e.aggregateType(), e.aggregateId(), e.aggregateVersion(), e.driverRef(), e.eventId(),
                    e.eventType(), e.topic(), e.partitionKey(), e.correlationId(), e.status(), e.attempts(),
                    e.maxAttempts(), e.nextAttemptAt(), e.claimedAt(), e.publishedAt(),
                    e.kafkaPartition(), e.kafkaOffset(), e.lastError(), e.createdAt(), e.updatedAt());
        }
    }
    public record OutboxFlushResponse(String service, OutboxRelayState relayState, long generation, int claimedCount,
            int publishedCount, int failedCount, long unpublishedCount, List<OutboxEventResponse> events) {
        static OutboxFlushResponse from(OutboxRelayService.FlushResult r) {
            return new OutboxFlushResponse(r.service(), r.relayState(), r.generation(), r.claimedCount(),
                    r.publishedCount(), r.failedCount(), r.unpublishedCount(),
                    r.events().stream().map(OutboxEventResponse::from).toList());
        }
    }
    public record OutboxRestartResponse(String service, OutboxRelayState relayState, long generation,
            int recoveredCount, int publishedCount, long unpublishedCount, List<OutboxEventResponse> events) {
        static OutboxRestartResponse from(OutboxRelayService.RestartResult r) {
            return new OutboxRestartResponse(r.service(), r.relayState(), r.generation(), r.recoveredCount(),
                    r.publishedCount(), r.unpublishedCount(),
                    r.events().stream().map(OutboxEventResponse::from).toList());
        }
    }
}
