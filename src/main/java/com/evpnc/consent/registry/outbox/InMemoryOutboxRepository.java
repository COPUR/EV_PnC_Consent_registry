package com.evpnc.consent.registry.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Thread-safe in-memory {@link OutboxRepository} enforcing HoL ordering, fencing, and idempotency. */
public class InMemoryOutboxRepository implements OutboxRepository {

    private final Clock clock;
    private final Object lock = new Object();
    private final AtomicLong seqGen = new AtomicLong();
    private final Map<UUID, OutboxEvent> entries = new LinkedHashMap<>();
    private final Set<UUID> seenEventIds = new HashSet<>();

    public InMemoryOutboxRepository(Clock clock) { this.clock = Objects.requireNonNull(clock, "clock"); }

    @Override public boolean insertIdempotent(OutboxEvent e) {
        Objects.requireNonNull(e, "event");
        synchronized (lock) {
            if (!seenEventIds.add(e.eventId())) { return false; }
            long seq = e.sequenceNo() > 0L ? e.sequenceNo() : seqGen.incrementAndGet();
            seqGen.accumulateAndGet(seq, Math::max);
            entries.put(e.outboxId(), e.transition(seq, e.status(), e.workerId(), e.claimToken(), e.claimedAt(),
                    e.leaseExpiresAt(), e.attempts(), e.nextAttemptAt(), e.publishedAt(),
                    e.kafkaPartition(), e.kafkaOffset(), e.lastError(), e.updatedAt()));
            return true;
        }
    }

    @Override public List<OutboxEvent> claimBatch(
            List<String> producers, int batchSize, Duration lease, String workerId, String claimToken) {
        if (batchSize <= 0 || producers == null || producers.isEmpty()) { return List.of(); }
        Objects.requireNonNull(lease);
        Objects.requireNonNull(workerId);
        Objects.requireNonNull(claimToken);
        synchronized (lock) {
            Instant now = clock.instant();
            Instant leaseExp = now.plus(lease);
            Set<String> prodSet = Set.copyOf(producers);
            List<OutboxEvent> snap = entries.values().stream()
                    .sorted(Comparator.comparingLong(OutboxEvent::sequenceNo)).toList();
            List<OutboxEvent> claimed = new ArrayList<>();
            for (OutboxEvent c : snap) {
                if (claimed.size() >= batchSize) { break; }
                if (isClaimable(c, prodSet, now) && !hasEarlierUnpublished(snap, c)) {
                    OutboxEvent upd = c.transition(c.sequenceNo(), OutboxStatus.IN_FLIGHT, workerId, claimToken,
                            now, leaseExp, c.attempts() + 1, c.nextAttemptAt(), c.publishedAt(),
                            c.kafkaPartition(), c.kafkaOffset(), c.lastError(), now);
                    entries.put(upd.outboxId(), upd);
                    claimed.add(upd);
                }
            }
            return List.copyOf(claimed);
        }
    }

    @Override public boolean markPublished(UUID outboxId, String claimToken, int part, long offset, Instant pubAt) {
        synchronized (lock) {
            OutboxEvent cur = claimedRow(outboxId, claimToken);
            if (cur == null) { return false; }
            Instant ts = pubAt != null ? pubAt : clock.instant();
            entries.put(outboxId, cur.transition(cur.sequenceNo(), OutboxStatus.PUBLISHED, null, null,
                    cur.claimedAt(), null, cur.attempts(), cur.nextAttemptAt(), ts, part, offset, null, ts));
            return true;
        }
    }
    @Override public boolean markFailed(UUID outboxId, String claimToken, String error, Instant nextAt) {
        synchronized (lock) {
            OutboxEvent cur = claimedRow(outboxId, claimToken);
            if (cur == null) { return false; }
            Instant now = clock.instant();
            boolean dead = cur.maxAttempts() > 0 && cur.attempts() >= cur.maxAttempts();
            Instant effNext = dead ? now : (nextAt != null ? nextAt
                    : now.plusMillis(OutboxSupport.computeBackoffMs(cur.attempts(), 500L, 5000L)));
            entries.put(outboxId, cur.transition(cur.sequenceNo(),
                    dead ? OutboxStatus.DEAD_LETTER : OutboxStatus.FAILED, null, null, cur.claimedAt(), null,
                    cur.attempts(), effNext, cur.publishedAt(), cur.kafkaPartition(), cur.kafkaOffset(),
                    OutboxSupport.sanitizeError(error), now));
            return true;
        }
    }
    @Override public boolean releaseUnattemptedToPending(UUID outboxId, String claimToken, Instant nextAt) {
        synchronized (lock) {
            OutboxEvent cur = claimedRow(outboxId, claimToken);
            if (cur == null) { return false; }
            Instant now = clock.instant();
            entries.put(outboxId, cur.transition(cur.sequenceNo(), OutboxStatus.PENDING, null, null, null,
                    null, Math.max(0, cur.attempts() - 1), nextAt != null ? nextAt : now,
                    cur.publishedAt(), cur.kafkaPartition(), cur.kafkaOffset(), cur.lastError(), now));
            return true;
        }
    }
    @Override public int recoverInterruptedInFlight(List<String> producers, String workerId) {
        if (producers == null || producers.isEmpty()) { return 0; }
        synchronized (lock) {
            Instant now = clock.instant();
            Set<String> prodSet = Set.copyOf(producers);
            int recovered = 0;
            for (Map.Entry<UUID, OutboxEvent> entry : entries.entrySet()) {
                OutboxEvent c = entry.getValue();
                if (c.status() == OutboxStatus.IN_FLIGHT && prodSet.contains(c.producerService())
                        && (Objects.equals(workerId, c.workerId())
                                || (c.leaseExpiresAt() != null && !c.leaseExpiresAt().isAfter(now)))) {
                    entry.setValue(c.transition(c.sequenceNo(), OutboxStatus.PENDING, null, null, c.claimedAt(),
                            null, c.attempts(), now, c.publishedAt(), c.kafkaPartition(), c.kafkaOffset(),
                            c.lastError(), now));
                    recovered++;
                }
            }
            return recovered;
        }
    }
    @Override public List<OutboxEvent> findEvents(String tenantId, List<String> producers, String topic,
            List<OutboxStatus> statuses, UUID aggregateId, String driverRef, int limit) {
        Objects.requireNonNull(tenantId, "tenantId");
        Set<String> prodSet = producers == null || producers.isEmpty() ? null : Set.copyOf(producers);
        Set<OutboxStatus> statSet = statuses == null || statuses.isEmpty() ? null : Set.copyOf(statuses);
        String normTopic = (topic == null || topic.isBlank()) ? null : topic.trim();
        String normDriver = (driverRef == null || driverRef.isBlank()) ? null : driverRef.trim();
        synchronized (lock) {
            return entries.values().stream().filter(e -> matches(e, tenantId, prodSet, aggregateId, normDriver))
                    .filter(e -> normTopic == null || e.topic().equals(normTopic))
                    .filter(e -> statSet == null || statSet.contains(e.status()))
                    .sorted(Comparator.comparingLong(OutboxEvent::sequenceNo))
                    .limit(Math.max(1, Math.min(limit, 500))).toList();
        }
    }
    @Override public OutboxStatusSummary getStatusSummary(
            String tenantId, List<String> producers, UUID aggregateId, String driverRef) {
        Objects.requireNonNull(tenantId, "tenantId");
        Set<String> prodSet = producers == null || producers.isEmpty() ? null : Set.copyOf(producers);
        String normDriver = (driverRef == null || driverRef.isBlank()) ? null : driverRef.trim();
        synchronized (lock) {
            Map<OutboxStatus, Long> c = new EnumMap<>(OutboxStatus.class);
            for (OutboxEvent e : entries.values()) {
                if (matches(e, tenantId, prodSet, aggregateId, normDriver)) { c.merge(e.status(), 1L, Long::sum); }
            }
            long p = c.getOrDefault(OutboxStatus.PENDING, 0L);
            long i = c.getOrDefault(OutboxStatus.IN_FLIGHT, 0L);
            long f = c.getOrDefault(OutboxStatus.FAILED, 0L);
            return new OutboxStatusSummary(p, i, f, c.getOrDefault(OutboxStatus.DEAD_LETTER, 0L),
                    c.getOrDefault(OutboxStatus.PUBLISHED, 0L), p + i + f);
        }
    }
    private OutboxEvent claimedRow(UUID outboxId, String claimToken) {
        OutboxEvent cur = entries.get(Objects.requireNonNull(outboxId));
        return (cur == null || cur.status() != OutboxStatus.IN_FLIGHT
                || !Objects.requireNonNull(claimToken).equals(cur.claimToken())) ? null : cur;
    }
    private static boolean matches(OutboxEvent e, String tId, Set<String> p, UUID aggId, String drv) {
        return e.tenantId().equals(tId) && (p == null || p.contains(e.producerService()))
                && (aggId == null || e.aggregateId().equals(aggId)) && (drv == null || drv.equals(e.driverRef()));
    }
    private static boolean isClaimable(OutboxEvent e, Set<String> producers, Instant now) {
        return producers.contains(e.producerService())
                && (((e.status() == OutboxStatus.PENDING || e.status() == OutboxStatus.FAILED)
                        && !e.nextAttemptAt().isAfter(now))
                        || (e.status() == OutboxStatus.IN_FLIGHT
                                && e.leaseExpiresAt() != null && !e.leaseExpiresAt().isAfter(now)));
    }
    private static boolean hasEarlierUnpublished(List<OutboxEvent> snapshot, OutboxEvent c) {
        for (OutboxEvent prev : snapshot) {
            if (prev.sequenceNo() >= c.sequenceNo()) { break; }
            if (prev.status().isUnpublished() && prev.topic().equals(c.topic())
                    && prev.partitionKey().equals(c.partitionKey())) { return true; }
        }
        return false;
    }
}
