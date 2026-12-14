package com.evpnc.consent.registry.propagation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.shared.DomainException;
import com.evpnc.consent.registry.shared.ErrorKind;
import com.evpnc.consent.registry.tenancy.InMemoryTenantRepository;
import com.evpnc.consent.registry.tenancy.PrincipalContext;
import com.evpnc.consent.registry.tenancy.PrincipalRole;
import com.evpnc.consent.registry.tenancy.TenantId;
import com.evpnc.consent.registry.tenancy.TenantProperties;
import com.evpnc.consent.registry.tenancy.TenantScopeService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PropagationServiceTest {

    private MutableClock clock;
    private TenantId tenantId;
    private PrincipalContext servicePrincipal;
    private AtomicBoolean shouldFailDispatch;
    private PropagationService propagationService;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-17T12:00:00Z"));
        tenantId = TenantId.of("tr-emsp-prop-01");
        servicePrincipal = new PrincipalContext(tenantId, "service:tr-emsp-prop-01", PrincipalRole.EMSP_SERVICE);
        shouldFailDispatch = new AtomicBoolean(true);

        TenantScopeService tenantScopeService = new TenantScopeService(
                new InMemoryTenantRepository(),
                new TenantProperties(),
                clock);
        PropagationDispatcher flakyDispatcher = task -> shouldFailDispatch.get()
                ? PropagationDispatcher.DispatchResult.failure("Hub HTTP 503 timeout")
                : PropagationDispatcher.DispatchResult.success("hub-recovered-ack");
        propagationService = new PropagationService(
                new InMemoryPropagationRepository(),
                flakyDispatcher,
                tenantScopeService,
                clock);
    }

    @Test
    void transitionsRetryableFailuresToDeadLetterAndRejectsDirectAck() {
        Instant revokedAt = clock.instant();
        PropagationTask task = propagationService.enqueueRevocation(
                new PropagationService.EnqueueRevocationCommand(
                        tenantId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        2,
                        "drv_dlq_001",
                        "hubject",
                        "ROAMING_TOKEN_SYNC",
                        "USER_WITHDREW_CONSENT",
                        revokedAt,
                        "corr-dlq-1"));

        assertThat(task.status()).isEqualTo(PropagationStatus.PENDING);
        assertThat(task.dueAt()).isEqualTo(revokedAt.plus(Duration.ofMinutes(15)));
        assertThat(task.isSlaBreachedAt(revokedAt.plus(Duration.ofMinutes(15)))).isFalse();
        assertThat(task.isSlaBreachedAt(revokedAt.plus(Duration.ofMinutes(15)).plusSeconds(1))).isTrue();

        PropagationService.DispatchSummary first = propagationService.dispatchPending(
                tenantId,
                servicePrincipal,
                null);
        assertThat(first.retryableFailureCount()).isEqualTo(1);
        assertThat(first.tasks().get(0).status()).isEqualTo(PropagationStatus.FAILED_RETRYABLE);
        assertThat(first.tasks().get(0).attemptCount()).isEqualTo(1);
        assertThat(first.tasks().get(0).lastError()).contains("503");

        clock.advance(Duration.ofMinutes(2));
        PropagationService.DispatchSummary second = propagationService.dispatchPending(
                tenantId,
                servicePrincipal,
                null);
        assertThat(second.retryableFailureCount()).isEqualTo(1);
        assertThat(second.tasks().get(0).status()).isEqualTo(PropagationStatus.FAILED_RETRYABLE);
        assertThat(second.tasks().get(0).attemptCount()).isEqualTo(2);

        clock.advance(Duration.ofMinutes(2));
        PropagationService.DispatchSummary third = propagationService.dispatchPending(
                tenantId,
                servicePrincipal,
                null);
        assertThat(third.deadLetterCount()).isEqualTo(1);
        assertThat(third.tasks().get(0).status()).isEqualTo(PropagationStatus.DEAD_LETTER);
        assertThat(third.tasks().get(0).attemptCount()).isEqualTo(3);

        PropagationService.DispatchSummary fourth = propagationService.dispatchPending(
                tenantId,
                servicePrincipal,
                null);
        assertThat(fourth.processedCount()).isZero();

        assertThatThrownBy(() -> propagationService.acknowledge(
                tenantId,
                servicePrincipal,
                task.taskId(),
                "late-ack"))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getErrorKind()).isEqualTo(ErrorKind.CONFLICT);
                    assertThat(de.getErrorCode()).isEqualTo("PROPAGATION_TASK_DEAD_LETTER");
                });
    }

    @Test
    void recoversRetryableTaskOnSubsequentDispatchWithinSla() {
        Instant revokedAt = clock.instant();
        PropagationTask task = propagationService.enqueueRevocation(
                new PropagationService.EnqueueRevocationCommand(
                        tenantId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        2,
                        "drv_retry_001",
                        "gireve",
                        "ROAMING_TOKEN_SYNC",
                        "DPO_ORDER",
                        revokedAt,
                        "corr-retry-1"));

        propagationService.dispatchPending(tenantId, servicePrincipal, "gireve");
        clock.advance(Duration.ofMinutes(5));
        shouldFailDispatch.set(false);

        PropagationService.DispatchSummary recovered = propagationService.dispatchPending(
                tenantId,
                servicePrincipal,
                "gireve");
        assertThat(recovered.deliveredCount()).isEqualTo(1);
        PropagationTask delivered = recovered.tasks().get(0);
        assertThat(delivered.taskId()).isEqualTo(task.taskId());
        assertThat(delivered.status()).isEqualTo(PropagationStatus.DELIVERED);
        assertThat(delivered.attemptCount()).isEqualTo(2);
        assertThat(delivered.lastError()).isNull();
        assertThat(delivered.hubAckReference()).isEqualTo("hub-recovered-ack");
        assertThat(delivered.isSlaBreachedAt(clock.instant())).isFalse();
    }

    @Test
    void fansOutMultiPartnerRevocationAndDeduplicatesSiblingsByCorrelationId() {
        TenantScopeService tenantScopeService = new TenantScopeService(
                new InMemoryTenantRepository(),
                new TenantProperties(),
                clock);
        InMemoryPropagationRepository repository = new InMemoryPropagationRepository();
        PropagationService fanOutService = new PropagationService(
                repository,
                task -> PropagationDispatcher.DispatchResult.success("ok-" + task.hubId()),
                tenantScopeService,
                clock,
                "hubject, gireve",
                2L,
                3,
                500L);

        Instant revokedAt = clock.instant();
        PropagationTask primary = fanOutService.enqueueRevocation(
                new PropagationService.EnqueueRevocationCommand(
                        tenantId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        2,
                        "drv_fanout_001",
                        "hubject",
                        "CHARGING-AUTHORISATION",
                        "USER_WITHDREW_CONSENT",
                        revokedAt,
                        "corr-shared-evj2"));

        assertThat(primary.hubId()).isEqualTo("hubject");
        assertThat(primary.dueAt()).isEqualTo(revokedAt.plusSeconds(2));

        List<PropagationTask> afterFirst = fanOutService.listTasks(
                tenantId,
                servicePrincipal,
                null,
                null,
                null);
        assertThat(afterFirst).hasSize(2);
        assertThat(afterFirst).extracting(PropagationTask::hubId).containsExactly("hubject", "gireve");

        fanOutService.enqueueRevocation(
                new PropagationService.EnqueueRevocationCommand(
                        tenantId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        2,
                        "drv_fanout_001",
                        "gireve",
                        "CHARGING-AUTHORISATION",
                        "USER_WITHDREW_CONSENT",
                        revokedAt,
                        "corr-shared-evj2"));

        assertThat(fanOutService.listTasks(tenantId, servicePrincipal, null, null, null)).hasSize(2);

        fanOutService.enqueueRevocation(
                new PropagationService.EnqueueRevocationCommand(
                        tenantId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        2,
                        "drv_fanout_001",
                        "gireve",
                        "CHARGING-AUTHORISATION",
                        "USER_WITHDREW_CONSENT",
                        revokedAt,
                        "corr-distinct-evj2"));

        assertThat(fanOutService.listTasks(tenantId, servicePrincipal, null, null, null)).hasSize(4);
    }

    @Test
    void transitionsFailedRetryableToEscalatedAfterSlaExpiryAndHonorsRetryDelay() {
        TenantScopeService tenantScopeService = new TenantScopeService(
                new InMemoryTenantRepository(),
                new TenantProperties(),
                clock);
        InMemoryPropagationRepository repository = new InMemoryPropagationRepository();
        PropagationDispatcher partnerSelectiveDispatcher = task -> "hubject".equals(task.hubId())
                ? PropagationDispatcher.DispatchResult.success("dryrun-hubject-" + task.taskId())
                : PropagationDispatcher.DispatchResult.failure(
                        "Partner HTTP 503: https://user:secret@gireve.example/hook?token=abc");
        PropagationService slaService = new PropagationService(
                repository,
                partnerSelectiveDispatcher,
                tenantScopeService,
                clock,
                "hubject,gireve",
                2L,
                3,
                500L);

        Instant revokedAt = clock.instant();
        slaService.enqueueRevocation(
                new PropagationService.EnqueueRevocationCommand(
                        tenantId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        2,
                        "drv_sla_001",
                        "hubject",
                        "CHARGING-AUTHORISATION",
                        "USER_WITHDREW_CONSENT",
                        revokedAt,
                        "corr-sla-evj2"));

        PropagationService.DispatchSummary first = slaService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(first.processedCount()).isEqualTo(2);
        assertThat(first.deliveredCount()).isEqualTo(1);
        assertThat(first.retryableFailureCount()).isEqualTo(1);
        assertThat(first.escalatedCount()).isZero();

        PropagationTask gireveFirst = first.tasks().stream()
                .filter(task -> "gireve".equals(task.hubId()))
                .findFirst()
                .orElseThrow();
        assertThat(gireveFirst.status()).isEqualTo(PropagationStatus.FAILED_RETRYABLE);
        assertThat(gireveFirst.escalated()).isFalse();
        assertThat(gireveFirst.nextAttemptAt()).isEqualTo(revokedAt.plusMillis(500));
        assertThat(gireveFirst.lastError()).doesNotContain("token=abc").doesNotContain("user:secret@");

        clock.advance(Duration.ofMillis(100));
        PropagationService.DispatchSummary tooEarly = slaService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(tooEarly.processedCount()).isZero();

        clock.advance(Duration.ofSeconds(2));
        PropagationService.DispatchSummary second = slaService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(second.processedCount()).isEqualTo(1);
        assertThat(second.escalatedCount()).isEqualTo(1);
        PropagationTask gireveEscalated = second.tasks().get(0);
        assertThat(gireveEscalated.status()).isEqualTo(PropagationStatus.ESCALATED);
        assertThat(gireveEscalated.escalated()).isTrue();
        assertThat(gireveEscalated.escalationReason()).isEqualTo("REVOCATION_SLA_BREACHED");
        assertThat(gireveEscalated.escalatedAt()).isEqualTo(clock.instant());
        assertThat(gireveEscalated.attemptCount()).isEqualTo(2);
        assertThat(gireveEscalated.isActionable()).isTrue();

        clock.advance(Duration.ofSeconds(1));
        PropagationService.DispatchSummary third = slaService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(third.escalatedCount()).isEqualTo(1);
        PropagationTask gireveMaxed = third.tasks().get(0);
        assertThat(gireveMaxed.status()).isEqualTo(PropagationStatus.ESCALATED);
        assertThat(gireveMaxed.attemptCount()).isEqualTo(3);
        assertThat(gireveMaxed.nextAttemptAt()).isNull();
        assertThat(gireveMaxed.isActionable()).isFalse();

        PropagationService.DispatchSummary fourth = slaService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(fourth.processedCount()).isZero();
    }

    @Test
    void revokingPncCertificateGrantEnqueuesPncPoolRemovalAndTracksSlaCompliance() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-15T00:00:00Z"));
        InMemoryPropagationRepository repo = new InMemoryPropagationRepository();
        TenantScopeService scopeService = new TenantScopeService(new InMemoryTenantRepository(),
                new TenantProperties(), clock);
        TenantId tenantId = TenantId.of("tr-pnc-pool-01");
        PrincipalContext servicePrincipal = new PrincipalContext(tenantId, "svc-pnc", PrincipalRole.EMSP_SERVICE);

        PropagationService pncService = new PropagationService(
                repo,
                task -> PropagationDispatcher.DispatchResult.success("pool-ack-" + task.hubId()),
                scopeService,
                clock,
                "",
                900L,
                3,
                0L,
                Optional.empty(),
                Optional.empty(),
                "ev.consent.revocation-propagation.v1",
                0,
                true,
                "pnc-pool",
                2);

        assertThat(pncService.slaSummary(tenantId, servicePrincipal).totalTasks()).isZero();
        assertThat(pncService.slaSummary(tenantId, servicePrincipal).meets99PctTarget()).isTrue();

        Instant revokedAt = clock.instant();
        pncService.enqueueRevocation(new PropagationService.EnqueueRevocationCommand(
                tenantId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                2,
                "drv_pnc_001",
                "hubject",
                "PNC_CERTIFICATE_PROVISIONING",
                "USER_WITHDREW_CONSENT",
                revokedAt,
                "corr-pnc-1"));

        // Non-PnC grant enqueues only its hub
        pncService.enqueueRevocation(new PropagationService.EnqueueRevocationCommand(
                tenantId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                2,
                "drv_tok_001",
                "hubject",
                "ROAMING_TOKEN_SYNC",
                "USER_WITHDREW_CONSENT",
                revokedAt,
                "corr-tok-1"));

        List<PropagationTask> all = pncService.listTasks(tenantId, servicePrincipal, null, null, null);
        assertThat(all).hasSize(3);
        assertThat(all.stream().filter(t -> "pnc-pool".equals(t.hubId())).toList()).hasSize(1);

        // Pending tasks not yet past dueAt are within SLA (must not report false 0% compliance)
        PropagationService.SlaComplianceSummary pendingSummary = pncService.slaSummary(tenantId, servicePrincipal);
        assertThat(pendingSummary.totalTasks()).isEqualTo(3);
        assertThat(pendingSummary.withinSlaCount()).isEqualTo(3);
        assertThat(pendingSummary.breachedCount()).isZero();
        assertThat(pendingSummary.compliancePct()).isEqualTo(100.0);
        assertThat(pendingSummary.meets99PctTarget()).isTrue();

        clock.advance(Duration.ofSeconds(120));
        PropagationService.DispatchSummary batch1 = pncService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(batch1.processedCount()).isEqualTo(2);
        PropagationService.DispatchSummary batch2 = pncService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(batch2.processedCount()).isEqualTo(1);

        PropagationService.SlaComplianceSummary summary = pncService.slaSummary(tenantId, servicePrincipal);
        assertThat(summary.totalTasks()).isEqualTo(3);
        assertThat(summary.deliveredCount()).isEqualTo(3);
        assertThat(summary.withinSlaCount()).isEqualTo(3);
        assertThat(summary.breachedCount()).isZero();
        assertThat(summary.compliancePct()).isEqualTo(100.0);
        assertThat(summary.p99LatencySeconds()).isLessThanOrEqualTo(900.0);
        assertThat(summary.meets99PctTarget()).isTrue();

        // Simulate a 4th task breaching the 900s SLA deadline
        pncService.enqueueRevocation(new PropagationService.EnqueueRevocationCommand(
                tenantId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                2,
                "drv_late_001",
                "hubject",
                "ROAMING_TOKEN_SYNC",
                "USER_WITHDREW_CONSENT",
                clock.instant(),
                "corr-late-1"));
        clock.advance(Duration.ofSeconds(901));
        PropagationService.SlaComplianceSummary breachedSummary = pncService.slaSummary(tenantId, servicePrincipal);
        assertThat(breachedSummary.totalTasks()).isEqualTo(4);
        assertThat(breachedSummary.withinSlaCount()).isEqualTo(3);
        assertThat(breachedSummary.breachedCount()).isEqualTo(1);
        assertThat(breachedSummary.compliancePct()).isEqualTo(75.0);
        assertThat(breachedSummary.meets99PctTarget()).isFalse();
    }

    @Test
    void dispatchDoesNotStarvePendingTasksBehindBackoffTasks() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-15T01:00:00Z"));
        InMemoryPropagationRepository repo = new InMemoryPropagationRepository();
        TenantScopeService scopeService = new TenantScopeService(new InMemoryTenantRepository(),
                new TenantProperties(), clock);
        TenantId tenantId = TenantId.of("tr-hol-01");
        PrincipalContext servicePrincipal = new PrincipalContext(tenantId, "svc-hol", PrincipalRole.EMSP_SERVICE);
        AtomicBoolean failHubject = new AtomicBoolean(true);

        PropagationService holService = new PropagationService(
                repo,
                task -> ("hubject".equals(task.hubId()) && failHubject.get())
                        ? PropagationDispatcher.DispatchResult.failure("temporary 503")
                        : PropagationDispatcher.DispatchResult.success("ack-" + task.hubId()),
                scopeService,
                clock,
                "",
                900L,
                3,
                5000L,
                Optional.empty(),
                Optional.empty(),
                "ev.consent.revocation-propagation.v1",
                0,
                true,
                "pnc-pool",
                2);

        Instant t0 = clock.instant();
        // 2 tasks put into backoff (nextAttemptAt = t0 + 5s)
        holService.enqueueRevocation(new PropagationService.EnqueueRevocationCommand(
                tenantId, UUID.randomUUID(), UUID.randomUUID(), 2, "drv_b1", "hubject",
                "ROAMING_TOKEN_SYNC", "USER_WITHDREW_CONSENT", t0, "corr-b1"));
        holService.enqueueRevocation(new PropagationService.EnqueueRevocationCommand(
                tenantId, UUID.randomUUID(), UUID.randomUUID(), 2, "drv_b2", "hubject",
                "ROAMING_TOKEN_SYNC", "USER_WITHDREW_CONSENT", t0, "corr-b2"));
        PropagationService.DispatchSummary backoffRun = holService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(backoffRun.retryableFailureCount()).isEqualTo(2);

        // Enqueue a fresh PENDING task while the first 2 are in backoff; batch=2 must still dispatch it
        holService.enqueueRevocation(new PropagationService.EnqueueRevocationCommand(
                tenantId, UUID.randomUUID(), UUID.randomUUID(), 2, "drv_p3", "gireve",
                "ROAMING_TOKEN_SYNC", "USER_WITHDREW_CONSENT", t0, "corr-p3"));
        PropagationService.DispatchSummary nextRun = holService.dispatchPending(tenantId, servicePrincipal, null);
        assertThat(nextRun.processedCount()).isEqualTo(1);
        assertThat(nextRun.deliveredCount()).isEqualTo(1);
        assertThat(nextRun.tasks().get(0).hubId()).isEqualTo("gireve");
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        private void advance(Duration delta) {
            current.updateAndGet(instant -> instant.plus(delta));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
