package com.evpnc.consent.registry.outbox;

import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.DisconnectException;
import org.apache.kafka.common.errors.InvalidProducerEpochException;
import org.apache.kafka.common.errors.NetworkException;
import org.apache.kafka.common.errors.ProducerFencedException;
import org.apache.kafka.common.errors.RetriableException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.common.utils.Utils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Kafka {@link OutboxPublisher} with idempotent producer ({@code acks=all}) and {@code read_committed} tail scan. */
public class KafkaOutboxPublisher implements OutboxPublisher, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(KafkaOutboxPublisher.class);
    private final ObjectMapper objectMapper;
    private final String bootstrapServers;
    private final String clientId;
    private final int maxBlockMs;
    private final int requestTimeoutMs;
    private final int deliveryTimeoutMs;
    private final int socketSetupTimeoutMs;
    private final long tailScanLimit;
    private final Supplier<Producer<String, String>> producerFactory;
    private final Supplier<Consumer<String, String>> consumerFactory;
    private final Object producerLock = new Object();
    private volatile Producer<String, String> producer;

    public KafkaOutboxPublisher(ObjectMapper om, String bs, String cid, int mb, int rt, int dt, int st) {
        this(om, bs, cid, mb, rt, dt, st, 200L, null, null);
    }

    public KafkaOutboxPublisher(ObjectMapper om, String bs, String cid, int mb, int rt, int dt, int st,
            long tailScanLimit) {
        this(om, bs, cid, mb, rt, dt, st, tailScanLimit, null, null);
    }

    public KafkaOutboxPublisher(ObjectMapper objectMapper, String bootstrapServers, String clientId, int maxBlockMs,
            int requestTimeoutMs, int deliveryTimeoutMs, int socketSetupTimeoutMs,
            Supplier<Producer<String, String>> producerFactory, Supplier<Consumer<String, String>> consumerFactory) {
        this(objectMapper, bootstrapServers, clientId, maxBlockMs, requestTimeoutMs, deliveryTimeoutMs,
                socketSetupTimeoutMs, 200L, producerFactory, consumerFactory);
    }

    public KafkaOutboxPublisher(ObjectMapper objectMapper, String bootstrapServers, String clientId, int maxBlockMs,
            int requestTimeoutMs, int deliveryTimeoutMs, int socketSetupTimeoutMs, long tailScanLimit,
            Supplier<Producer<String, String>> producerFactory, Supplier<Consumer<String, String>> consumerFactory) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.bootstrapServers = bootstrapServers == null ? "" : bootstrapServers.trim();
        this.clientId = (clientId == null || clientId.isBlank()) ? "con-registry-outbox" : clientId.trim();
        this.maxBlockMs = Math.max(100, maxBlockMs);
        this.requestTimeoutMs = Math.max(100, requestTimeoutMs);
        this.deliveryTimeoutMs = Math.max(this.requestTimeoutMs, deliveryTimeoutMs);
        this.socketSetupTimeoutMs = Math.max(100, socketSetupTimeoutMs);
        this.tailScanLimit = Math.max(1L, tailScanLimit);
        this.producerFactory = producerFactory != null
                ? producerFactory : () -> new KafkaProducer<>(buildProducerProperties());
        this.consumerFactory = consumerFactory != null
                ? consumerFactory : () -> new KafkaConsumer<>(buildConsumerProperties());
    }

    @Override public PublishReceipt publish(OutboxEvent event) {
        Objects.requireNonNull(event, "event");
        if (bootstrapServers.isBlank()) {
            throw new OutboxPublishException("CON_KAFKA_BOOTSTRAP_SERVERS is not configured", true);
        }
        ProducerRecord<String, String> rec = new ProducerRecord<>(
                event.topic(), null, event.partitionKey(), event.payloadJson(), buildRecordHeaders(event));
        try {
            RecordMetadata md = getOrCreateProducer().send(rec)
                    .get(Math.max(250L, deliveryTimeoutMs + 300L), TimeUnit.MILLISECONDS);
            return new PublishReceipt(md.partition(), md.offset());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OutboxPublishException("Interrupted publishing outbox event", ex, true);
        } catch (TimeoutException | ExecutionException | KafkaException ex) {
            Throwable cause = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
            if (isFencingException(cause)) { resetSession(); }
            throw new OutboxPublishException(
                    "Kafka publish failed: " + cause.getMessage(), cause, isRetriableKafkaThrowable(cause));
        }
    }

    @Override public Optional<PublishReceipt> findPublishedEvent(String topic, String partitionKey, UUID eventId) {
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(eventId, "eventId");
        if (bootstrapServers.isBlank()) { return Optional.empty(); }
        String expectedId = eventId.toString();
        Duration apiTimeout = Duration.ofMillis(requestTimeoutMs);
        try (Consumer<String, String> consumer = consumerFactory.get()) {
            List<PartitionInfo> parts = consumer.partitionsFor(topic, apiTimeout);
            if (parts == null || parts.isEmpty()) { return Optional.empty(); }
            byte[] kb = (partitionKey == null ? "" : partitionKey).getBytes(StandardCharsets.UTF_8);
            int idx = kb.length == 0 ? 0 : Utils.toPositive(Utils.murmur2(kb)) % parts.size();
            TopicPartition tp = new TopicPartition(topic, parts.get(idx).partition());
            consumer.assign(List.of(tp));
            long begin = consumer.beginningOffsets(List.of(tp), apiTimeout).getOrDefault(tp, 0L);
            long end = consumer.endOffsets(List.of(tp), apiTimeout).getOrDefault(tp, 0L);
            if (end <= begin) { return Optional.empty(); }
            consumer.seek(tp, Math.max(begin, end - tailScanLimit));
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(500L, deliveryTimeoutMs));
            for (int empty = 0; System.nanoTime() < deadline; ) {
                ConsumerRecords<String, String> recs = consumer.poll(Duration.ofMillis(100));
                for (ConsumerRecord<String, String> rec : recs.records(tp)) {
                    if (matchesEventId(rec, expectedId)) {
                        return Optional.of(new PublishReceipt(rec.partition(), rec.offset()));
                    }
                }
                if (consumer.position(tp) >= end || (recs.isEmpty() && ++empty >= 3)) { break; }
                if (!recs.isEmpty()) { empty = 0; }
            }
            return Optional.empty();
        } catch (KafkaException ex) {
            if (isRetriableKafkaThrowable(ex)) {
                throw new OutboxPublishException("Kafka unreachable during tail check: " + ex.getMessage(), ex, true);
            }
            log.warn("Non-retriable Kafka error during tail check for topic={}: {}", topic, ex.getMessage());
            return Optional.empty();
        }
    }

    @Override public void resetSession() {
        synchronized (producerLock) {
            Producer<String, String> active = this.producer;
            this.producer = null;
            if (active != null) {
                try { active.close(Duration.ofSeconds(2)); }
                catch (RuntimeException ex) { log.warn("Failed closing KafkaProducer cleanly: {}", ex.getMessage()); }
            }
        }
    }

    @PreDestroy @Override public void close() { resetSession(); }

    Properties buildProducerProperties() {
        return props(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers, ProducerConfig.CLIENT_ID_CONFIG,
                clientId, ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName(),
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName(),
                ProducerConfig.ACKS_CONFIG, "all", ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true,
                ProducerConfig.RETRIES_CONFIG, Integer.MAX_VALUE, ProducerConfig.LINGER_MS_CONFIG, 0,
                ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5, ProducerConfig.MAX_BLOCK_MS_CONFIG, maxBlockMs,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, requestTimeoutMs,
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, deliveryTimeoutMs,
                ProducerConfig.RETRY_BACKOFF_MS_CONFIG, 100, ProducerConfig.RETRY_BACKOFF_MAX_MS_CONFIG, 500,
                ProducerConfig.RECONNECT_BACKOFF_MS_CONFIG, 100, ProducerConfig.RECONNECT_BACKOFF_MAX_MS_CONFIG, 1000);
    }

    Properties buildConsumerProperties() {
        return props(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.CLIENT_ID_CONFIG, clientId + "-tail-check",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed",
                ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, requestTimeoutMs,
                ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, Math.max(requestTimeoutMs, deliveryTimeoutMs));
    }

    private Properties props(Object... kv) {
        Properties p = new Properties();
        p.put("socket.connection.setup.timeout.ms", socketSetupTimeoutMs);
        p.put("socket.connection.setup.timeout.max.ms", Math.max(socketSetupTimeoutMs, maxBlockMs));
        for (int i = 0; i + 1 < kv.length; i += 2) { p.put(kv[i], kv[i + 1]); }
        return p;
    }
    private Producer<String, String> getOrCreateProducer() {
        Producer<String, String> existing = this.producer;
        if (existing != null) { return existing; }
        synchronized (producerLock) {
            if (this.producer == null) { this.producer = producerFactory.get(); }
            return this.producer;
        }
    }
    private List<Header> buildRecordHeaders(OutboxEvent event) {
        Map<String, String> map = new LinkedHashMap<>();
        if (event.headersJson() != null && !event.headersJson().isBlank()) {
            try {
                Map<?, ?> parsed = objectMapper.readValue(event.headersJson(), Map.class);
                if (parsed != null) {
                    parsed.forEach((k, v) -> {
                        if (k != null && v != null) { map.put(String.valueOf(k), String.valueOf(v)); }
                    });
                }
            } catch (JacksonException ex) {
                log.debug("Ignoring headers_json for {}: {}", event.eventId(), ex.getMessage());
            }
        }
        UUID mandateGrantId = OutboxSupport.AGGREGATE_CONSENT_GRANT.equals(event.aggregateType())
                ? event.aggregateId()
                : null;
        OutboxSupport.applyDefaultCloudEventHeaders(map, event.eventId(), event.topic(), event.createdAt(),
                event.aggregateId(), OutboxSupport.resolveOrGenerateTraceparent(event.traceparent()),
                event.correlationId(), mandateGrantId, event.tenantId(), false);
        map.put("outbox_sequence_no", Long.toString(event.sequenceNo()));
        List<Header> out = new ArrayList<>(map.size());
        map.forEach((k, v) -> out.add(new RecordHeader(k, v.getBytes(StandardCharsets.UTF_8))));
        return out;
    }
    private boolean matchesEventId(ConsumerRecord<String, String> rec, String expectedId) {
        Header h = rec.headers().lastHeader("ce_id");
        if (h == null) { h = rec.headers().lastHeader("event_id"); }
        if (h != null && h.value() != null
                && expectedId.equalsIgnoreCase(new String(h.value(), StandardCharsets.UTF_8).trim())) { return true; }
        if (rec.value() != null && !rec.value().isBlank()) {
            try {
                Map<?, ?> parsed = objectMapper.readValue(rec.value(), Map.class);
                Object payloadEventId = parsed != null ? parsed.get("eventId") : null;
                return payloadEventId != null && expectedId.equalsIgnoreCase(String.valueOf(payloadEventId));
            } catch (JacksonException ex) { log.debug("Ignoring non-JSON tail payload: {}", ex.getMessage()); }
        }
        return false;
    }
    private static boolean isFencingException(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof ProducerFencedException || c instanceof InvalidProducerEpochException) { return true; }
        }
        return false;
    }
    static boolean isRetriableKafkaThrowable(Throwable t) {
        int depth = 0;
        for (Throwable c = t; c != null && depth < 8; c = c.getCause(), depth++) {
            if (c instanceof RetriableException || c instanceof org.apache.kafka.common.errors.TimeoutException
                    || c instanceof TimeoutException || c instanceof NetworkException
                    || c instanceof DisconnectException
                    || (c instanceof OutboxPublishException ope && ope.isBrokerRetriable())) { return true; }
        }
        return false;
    }
}
