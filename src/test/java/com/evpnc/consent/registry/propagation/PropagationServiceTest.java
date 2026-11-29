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
