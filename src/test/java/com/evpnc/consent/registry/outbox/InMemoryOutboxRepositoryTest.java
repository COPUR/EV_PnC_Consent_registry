package com.evpnc.consent.registry.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.shared.DomainException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InMemoryOutboxRepositoryTest {

    @Test
    void enforcesIdempotencyHeadOfLineOrderingFencingBackoffAndRecovery() {
        var clock = new OutboxTestFixtures.MutableClock(Instant.parse("2026-12-06T12:00:00Z"));
        InMemoryOutboxRepository repo = new InMemoryOutboxRepository(clock);
        List<String> producers = List.of("consent-registry");
        UUID g1 = UUID.randomUUID();
        OutboxEvent ev1 = OutboxTestFixtures.grantEvent("t1", g1, 2, "drv_1", 2, clock.instant());
        OutboxEvent ev2 = OutboxTestFixtures.grantEvent("t1", g1, 3, "drv_1", 2, clock.instant());
        OutboxEvent evOther = OutboxTestFixtures.grantEvent("t1", UUID.randomUUID(), 1, "drv_2", 1, clock.instant());
        assertThat(repo.insertIdempotent(ev1)).isTrue();
        assertThat(repo.insertIdempotent(ev1)).isFalse();
        assertThat(repo.insertIdempotent(ev2)).isTrue();
        assertThat(repo.insertIdempotent(evOther)).isTrue();
        assertThat(repo.claimBatch(producers, 10, Duration.ofSeconds(10), "worker-1", "claim-1"))
                .extracting(OutboxEvent::eventId).containsExactly(ev1.eventId(), evOther.eventId());
        assertThat(repo.markPublished(ev1.outboxId(), "wrong-claim", 0, 1L, clock.instant())).isFalse();
        assertThat(repo.releaseUnattemptedToPending(evOther.outboxId(), "claim-1", clock.instant())).isTrue();
        assertThat(repo.markFailed(ev1.outboxId(), "claim-1",
                "https://user:secret@kafka:9092/err?token=abc", null)).isTrue();
        var s = repo.getStatusSummary("t1", producers, null, null);
        assertThat(List.of(s.pendingCount(), s.failedCount(), s.unpublishedCount())).containsExactly(2L, 1L, 3L);
        assertThat(repo.findEvents("t1", producers, "ev.consent.grant-changed.v1",
                List.of(OutboxStatus.parseFilterStatus("FAILED_RETRYABLE")), g1, "drv_1", 10)).singleElement()
                .satisfies(r -> assertThat(r.lastError()).doesNotContain("secret").doesNotContain("token=abc"));
        clock.advance(Duration.ofSeconds(1));
        assertThat(repo.claimBatch(producers, 10, Duration.ofSeconds(5), "worker-1", "claim-2")).hasSize(2);
        assertThat(repo.recoverInterruptedInFlight(producers, "other-worker")).isZero();
        assertThat(repo.recoverInterruptedInFlight(producers, "worker-1")).isEqualTo(2);
        clock.advance(Duration.ofSeconds(6));
        assertThat(repo.claimBatch(producers, 10, Duration.ofSeconds(5), "worker-2", "claim-3")).hasSize(2);
        assertThat(repo.markFailed(ev1.outboxId(), "claim-3", "boom", clock.instant())).isTrue();
        assertThat(repo.markPublished(evOther.outboxId(), "claim-3", 0, 10L, clock.instant())).isTrue();
        assertThat(repo.findEvents("t1", producers, null, List.of(OutboxStatus.DEAD_LETTER), null, null, 10))
                .extracting(OutboxEvent::eventId).containsExactly(ev1.eventId());
        assertThat(repo.claimBatch(producers, 10, Duration.ofSeconds(5), "worker-2", "claim-4"))
                .extracting(OutboxEvent::eventId).containsExactly(ev2.eventId());
    }

    @Test
    void validatesOutboxStatusFilterAliases() {
        assertThat(OutboxStatus.parseFilterStatus("failed_retryable")).isEqualTo(OutboxStatus.FAILED);
        assertThat(OutboxStatus.parseFilterStatus("PENDING")).isEqualTo(OutboxStatus.PENDING);
        assertThatThrownBy(() -> OutboxStatus.parseFilterStatus("UNKNOWN")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> OutboxStatus.parseFilterStatus(" ")).isInstanceOf(DomainException.class);
    }
}
