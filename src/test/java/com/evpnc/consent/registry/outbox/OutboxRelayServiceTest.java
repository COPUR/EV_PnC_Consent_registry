package com.evpnc.consent.registry.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OutboxRelayServiceTest {

    @Test
    void handlesBrokerOutageFailFastReleaseTailDeduplicationAndRestartRecovery() {
        var clock = new OutboxTestFixtures.MutableClock(Instant.parse("2026-12-06T12:00:00Z"));
        InMemoryOutboxRepository repo = new InMemoryOutboxRepository(clock);
        StubPublisher pub = new StubPublisher();
        OutboxRelayService relay = new OutboxRelayService(repo, pub, clock,
                List.of("consent-registry"), false, 500L, 20, 10, 500L, 5000L, "worker-a");
        UUID g1 = UUID.randomUUID();
        OutboxEvent ev1 = OutboxTestFixtures.grantEvent("t1", g1, 2, "drv_r1", 0, clock.instant());
        repo.insertIdempotent(ev1);
        repo.insertIdempotent(OutboxTestFixtures.grantEvent("t1", UUID.randomUUID(), 2, "drv_r2", 0, clock.instant()));
        pub.failRetriable.set(true);
        var outage = relay.flush("t1", null);
        assertThat(List.of(outage.claimedCount(), outage.publishedCount(), outage.failedCount()))
                .containsExactly(2, 0, 1);
        assertThat(outage.unpublishedCount()).isEqualTo(2L);
        List<OutboxEvent> after = repo.findEvents("t1", null, null, null, null, null, 10);
        assertThat(after).extracting(OutboxEvent::status).containsExactly(OutboxStatus.FAILED, OutboxStatus.PENDING);
        assertThat(after).extracting(OutboxEvent::attempts).containsExactly(1, 0);

        clock.advance(Duration.ofSeconds(1));
        pub.failRetriable.set(false);
        pub.preCommitted.put(ev1.eventId(), new OutboxPublisher.PublishReceipt(0, 77L));
        var partial = relay.flush("t1", 1);
        assertThat(List.of(partial.claimedCount(), partial.publishedCount(), pub.publishCalls.get()))
                .containsExactly(1, 1, 0);
        assertThat(partial.unpublishedCount()).isEqualTo(1L);
        assertThat(repo.findEvents("t1", null, null, List.of(OutboxStatus.PUBLISHED), g1, null, 10)
                .get(0).kafkaOffset()).isEqualTo(77L);
        assertThat(relay.pause("t1").relayState()).isEqualTo(OutboxRelayState.PAUSED);
        var res = relay.restart("t1", true);
        assertThat(res.relayState()).isEqualTo(OutboxRelayState.RUNNING);
        assertThat(List.of(res.generation(), (long) res.publishedCount(), res.unpublishedCount()))
                .containsExactly(2L, 1L, 0L);
        assertThat(pub.resetCalls.get()).isEqualTo(1);
        assertThat(pub.publishCalls.get()).isEqualTo(1);
        relay.shutdown();
        assertThat(relay.currentState()).isEqualTo(OutboxRelayState.STOPPED);
    }

    @Test
    void enforcesHeadOfLineBlockingOnNonRetriableErrorAndRecoversOnStartup() {
        var clock = new OutboxTestFixtures.MutableClock(Instant.parse("2026-12-06T12:00:00Z"));
        InMemoryOutboxRepository repo = new InMemoryOutboxRepository(clock);
        StubPublisher pub = new StubPublisher();
        OutboxRelayService relay = new OutboxRelayService(repo, pub, clock,
                List.of("consent-registry"), true, 50L, 20, 10, 500L, 5000L, "worker-b");
        UUID g1 = UUID.randomUUID();
        OutboxEvent seq1 = OutboxTestFixtures.grantEvent("t1", g1, 1, "drv_r3", 0, clock.instant());
        repo.insertIdempotent(seq1);
        repo.insertIdempotent(OutboxTestFixtures.grantEvent("t1", g1, 2, "drv_r3", 0, clock.instant()));
        repo.claimBatch(List.of("consent-registry"), 1, Duration.ofSeconds(10),
                "worker-b", UUID.randomUUID().toString());
        relay.onApplicationReady();
        pub.failNonRetriable.set(seq1.eventId());
        assertThat(relay.flush("t1", 10).failedCount()).isEqualTo(1);
        assertThat(repo.findEvents("t1", null, null, null, null, null, 10))
                .extracting(OutboxEvent::status).containsExactly(OutboxStatus.FAILED, OutboxStatus.PENDING);

        clock.advance(Duration.ofSeconds(2));
        pub.failNonRetriable.set(null);
        relay.resume("t1");
        relay.pollOnceSafely();
        var st = relay.getStatus("t1", null, null);
        assertThat(st.unpublishedCount()).isZero();
        assertThat(st.publishedCount()).isEqualTo(2L);
        assertThat(relay.currentGeneration()).isEqualTo(1L);
        assertThat(relay.workerId()).isEqualTo("worker-b");
        relay.shutdown();
    }

    private static final class StubPublisher implements OutboxPublisher {
        private final AtomicBoolean failRetriable = new AtomicBoolean(false);
        private final AtomicReference<UUID> failNonRetriable = new AtomicReference<>();
        private final AtomicInteger publishCalls = new AtomicInteger();
        private final AtomicInteger resetCalls = new AtomicInteger();
        private final Map<UUID, PublishReceipt> preCommitted = new ConcurrentHashMap<>();

        @Override public PublishReceipt publish(OutboxEvent event) {
            if (failRetriable.get()) { throw new OutboxPublishException("simulated broker pause", true); }
            if (event.eventId().equals(failNonRetriable.get())) { throw new OutboxPublishException("bad json", false); }
            return new PublishReceipt(0, publishCalls.incrementAndGet());
        }

        @Override public Optional<PublishReceipt> findPublishedEvent(String topic, String key, UUID eventId) {
            return Optional.ofNullable(preCommitted.get(eventId));
        }

        @Override public void resetSession() { resetCalls.incrementAndGet(); }
    }
}
