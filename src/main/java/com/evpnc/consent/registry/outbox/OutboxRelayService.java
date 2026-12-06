package com.evpnc.consent.registry.outbox;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/** Single-flight outbox relay worker with lease recovery, tail deduplication, fail-fast, and restart controls. */
public class OutboxRelayService {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);
    private final OutboxRepository outboxRepository;
    private final OutboxPublisher outboxPublisher;
    private final Clock clock;
    private final List<String> producers;
    private final int defaultBatchSize;
    private final Duration leaseDuration;
    private final long retryDelayMs;
    private final long maxRetryDelayMs;
    private final String workerId;
    private final ReentrantLock relayExecutionLock = new ReentrantLock();
    private final AtomicReference<OutboxRelayState> state = new AtomicReference<>(OutboxRelayState.RUNNING);
    private final AtomicLong generation = new AtomicLong(1L);
    private final AtomicBoolean abortBatchRequested = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler;

    public OutboxRelayService(OutboxRepository repo, OutboxPublisher pub, Clock clock, List<String> producers,
            boolean enabled, long pollMs, int batchSize, int leaseSec, long retryMs, long maxRetryMs) {
        this(repo, pub, clock, producers, enabled, pollMs, batchSize, leaseSec, retryMs, maxRetryMs, null);
    }

    public OutboxRelayService(OutboxRepository repo, OutboxPublisher pub, Clock clock, List<String> producers,
            boolean enabled, long pollMs, int batchSize, int leaseSec, long retryMs, long maxRetryMs, String workerId) {
        this.outboxRepository = Objects.requireNonNull(repo, "outboxRepository");
        this.outboxPublisher = Objects.requireNonNull(pub, "outboxPublisher");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.producers = (producers == null || producers.isEmpty())
                ? List.of(OutboxSupport.PRODUCER_CONSENT_REGISTRY) : List.copyOf(producers);
        this.defaultBatchSize = Math.max(1, Math.min(batchSize, 500));
        this.leaseDuration = Duration.ofSeconds(Math.max(2, leaseSec));
        this.retryDelayMs = Math.max(0L, retryMs);
        this.maxRetryDelayMs = Math.max(this.retryDelayMs, maxRetryMs);
        this.workerId = (workerId == null || workerId.isBlank())
                ? "registry-" + UUID.randomUUID().toString().substring(0, 8) : workerId.trim();
        if (enabled) {
            long ms = Math.max(50L, pollMs);
            this.scheduler = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofVirtual().name("con-registry-outbox-relay-", 0).factory());
            this.scheduler.scheduleWithFixedDelay(this::pollOnceSafely, ms, ms, TimeUnit.MILLISECONDS);
        } else { this.scheduler = null; }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        try { outboxRepository.recoverInterruptedInFlight(producers, workerId); }
        catch (RuntimeException ex) { log.warn("Outbox startup recovery deferred: {}", ex.getMessage()); }
    }

    @PreDestroy public void shutdown() {
        abortBatchRequested.set(true);
        state.set(OutboxRelayState.STOPPED);
        if (scheduler != null) {
            scheduler.shutdown();
            try { if (!scheduler.awaitTermination(3L, TimeUnit.SECONDS)) { scheduler.shutdownNow(); } }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); scheduler.shutdownNow(); }
        }
    }

    public void pollOnceSafely() {
        if (state.get() != OutboxRelayState.RUNNING || abortBatchRequested.get()) { return; }
        try {
            relayExecutionLock.lock();
            try { if (state.get() == OutboxRelayState.RUNNING) { executeFlushLocked(null, null, true); } }
            finally { relayExecutionLock.unlock(); }
        } catch (RuntimeException ex) { log.warn("Outbox background poll failed: {}", ex.getMessage()); }
    }

    public OutboxRelayState currentState() { return state.get(); }
    public long currentGeneration() { return generation.get(); }
    public String workerId() { return workerId; }
    public OutboxRelayStatusView pause(String tenantId) {
        abortBatchRequested.set(true); state.set(OutboxRelayState.PAUSED); return getStatus(tenantId, null, null);
    }
    public OutboxRelayStatusView resume(String tenantId) {
        abortBatchRequested.set(false); state.set(OutboxRelayState.RUNNING); return getStatus(tenantId, null, null);
    }
    public OutboxRelayStatusView getStatus(String tenantId, UUID aggregateId, String driverRef) {
        var s = outboxRepository.getStatusSummary(tenantId, producers, aggregateId, driverRef);
        return new OutboxRelayStatusView("registry", tenantId, state.get(), generation.get(), s.pendingCount(),
                s.inFlightCount(), s.failedCount(), s.deadLetterCount(), s.publishedCount(), s.unpublishedCount());
    }
    public List<OutboxEvent> findEvents(String tenantId, String topic, List<OutboxStatus> statuses,
            UUID aggregateId, String driverRef, int limit) {
        return outboxRepository.findEvents(tenantId, producers, topic, statuses, aggregateId, driverRef, limit);
    }

    public FlushResult flush(String tenantId, Integer maxEvents) {
        relayExecutionLock.lock();
        try {
            OutboxRelayState cur = state.get();
            if (cur == OutboxRelayState.STOPPED || cur == OutboxRelayState.RESTARTING) {
                return new FlushResult("registry", cur, generation.get(), 0, 0, 0,
                        unpublishedCountFor(tenantId), List.of());
            }
            return executeFlushLocked(tenantId, maxEvents, false);
        } finally { relayExecutionLock.unlock(); }
    }

    public RestartResult restart(String tenantId, boolean flushImmediately) {
        state.set(OutboxRelayState.RESTARTING);
        abortBatchRequested.set(true);
        relayExecutionLock.lock();
        try {
            outboxPublisher.resetSession();
            int recovered = outboxRepository.recoverInterruptedInFlight(producers, workerId);
            long gen = generation.incrementAndGet();
            abortBatchRequested.set(false);
            state.set(OutboxRelayState.RUNNING);
            FlushResult fr = flushImmediately ? executeFlushLocked(tenantId, null, false) : new FlushResult(
                    "registry", state.get(), gen, 0, 0, 0, unpublishedCountFor(tenantId), List.of());
            return new RestartResult("registry", state.get(), gen, recovered,
                    fr.publishedCount(), fr.unpublishedCount(), fr.events());
        } finally { relayExecutionLock.unlock(); }
    }

    private long unpublishedCountFor(String tenantId) {
        return tenantId == null ? 0L
                : outboxRepository.getStatusSummary(tenantId, producers, null, null).unpublishedCount();
    }

    private FlushResult executeFlushLocked(String tenantId, Integer maxEvents, boolean stopOnPause) {
        boolean capped = maxEvents != null && maxEvents > 0;
        int rem = capped ? Math.min(maxEvents, 500) : Integer.MAX_VALUE;
        int claimedTotal = 0;
        int pubTotal = 0;
        int failTotal = 0;
        List<OutboxEvent> events = new ArrayList<>();
        Set<String> blocked = new HashSet<>();
        for (int it = 0; it < (capped ? 10 : 25) && rem > 0 && !shouldAbort(stopOnPause); it++) {
            String token = UUID.randomUUID().toString();
            List<OutboxEvent> claimed = outboxRepository.claimBatch(producers,
                    capped ? Math.min(defaultBatchSize, rem) : defaultBatchSize, leaseDuration, workerId, token);
            if (claimed.isEmpty()) { break; }
            claimedTotal += claimed.size();
            rem = capped ? rem - claimed.size() : rem;
            boolean stop = false;
            for (int i = 0; i < claimed.size(); i++) {
                OutboxEvent row = claimed.get(i);
                if (shouldAbort(stopOnPause)) {
                    releaseRemaining(claimed, i, token, clock.instant()); stop = true; break;
                }
                String key = row.topic() + "|" + row.partitionKey();
                if (blocked.contains(key)) {
                    outboxRepository.releaseUnattemptedToPending(row.outboxId(), token, nextRetryAt(row)); continue;
                }
                try {
                    OutboxPublisher.PublishReceipt rec = publishOrDeduplicate(row);
                    Instant pubAt = clock.instant();
                    if (outboxRepository.markPublished(row.outboxId(), token, rec.partition(), rec.offset(), pubAt)) {
                        pubTotal++;
                        if (tenantId == null || tenantId.equals(row.tenantId())) {
                            events.add(row.transition(row.sequenceNo(), OutboxStatus.PUBLISHED, null, null,
                                    row.claimedAt(), null, row.attempts(), row.nextAttemptAt(), pubAt,
                                    rec.partition(), rec.offset(), null, pubAt));
                        }
                    }
                } catch (RuntimeException ex) {
                    failTotal++;
                    Instant nextAt = recordFailure(row, token, ex, tenantId, events);
                    if (isBrokerFailure(ex)) { releaseRemaining(claimed, i + 1, token, nextAt); stop = true; break; }
                    blocked.add(key);
                }
            }
            if (stop || failTotal > 0 || shouldAbort(stopOnPause)) { break; }
        }
        return new FlushResult("registry", state.get(), generation.get(), claimedTotal,
                pubTotal, failTotal, unpublishedCountFor(tenantId), List.copyOf(events));
    }

    private Instant recordFailure(
            OutboxEvent row, String token, RuntimeException ex, String tenantId, List<OutboxEvent> events) {
        Instant now = clock.instant();
        Instant nextAt = nextRetryAt(row);
        String err = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
        outboxRepository.markFailed(row.outboxId(), token, err, nextAt);
        if (tenantId == null || tenantId.equals(row.tenantId())) {
            boolean dead = row.maxAttempts() > 0 && row.attempts() >= row.maxAttempts();
            events.add(row.transition(row.sequenceNo(), dead ? OutboxStatus.DEAD_LETTER : OutboxStatus.FAILED,
                    null, null, row.claimedAt(), null, row.attempts(), dead ? now : nextAt, row.publishedAt(),
                    row.kafkaPartition(), row.kafkaOffset(), OutboxSupport.sanitizeError(err), now));
        }
        return nextAt;
    }

    private Instant nextRetryAt(OutboxEvent row) {
        return clock.instant().plusMillis(
                OutboxSupport.computeBackoffMs(row.attempts(), retryDelayMs, maxRetryDelayMs));
    }
    private OutboxPublisher.PublishReceipt publishOrDeduplicate(OutboxEvent row) {
        if (row.attempts() > 1) {
            Optional<OutboxPublisher.PublishReceipt> ex =
                    outboxPublisher.findPublishedEvent(row.topic(), row.partitionKey(), row.eventId());
            if (ex.isPresent()) { return ex.get(); }
        }
        return outboxPublisher.publish(row);
    }
    private void releaseRemaining(List<OutboxEvent> claimed, int startIdx, String token, Instant nextAt) {
        for (int j = startIdx; j < claimed.size(); j++) {
            outboxRepository.releaseUnattemptedToPending(claimed.get(j).outboxId(), token, nextAt);
        }
    }
    private boolean shouldAbort(boolean stopOnPause) {
        OutboxRelayState cur = state.get();
        return cur == OutboxRelayState.RESTARTING || cur == OutboxRelayState.STOPPED
                || (stopOnPause && (cur == OutboxRelayState.PAUSED || abortBatchRequested.get()));
    }
    private static boolean isBrokerFailure(RuntimeException ex) {
        return (ex instanceof OutboxPublisher.OutboxPublishException ope && ope.isBrokerRetriable())
                || KafkaOutboxPublisher.isRetriableKafkaThrowable(ex);
    }

    public record OutboxRelayStatusView(String service, String tenantId, OutboxRelayState relayState, long generation,
            long pendingCount, long inFlightCount, long failedCount, long deadLetterCount,
            long publishedCount, long unpublishedCount) { }
    public record FlushResult(String service, OutboxRelayState relayState, long generation, int claimedCount,
            int publishedCount, int failedCount, long unpublishedCount, List<OutboxEvent> events) { }
    public record RestartResult(String service, OutboxRelayState relayState, long generation, int recoveredCount,
            int publishedCount, long unpublishedCount, List<OutboxEvent> events) { }
}
