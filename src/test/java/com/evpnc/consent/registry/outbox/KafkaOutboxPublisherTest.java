package com.evpnc.consent.registry.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.common.utils.Utils;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class KafkaOutboxPublisherTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void buildsIdempotentFailFastConfigAndPublishesCloudEventHeaders() {
        MockProducer<String, String> prod = new MockProducer<>(
                true, null, new StringSerializer(), new StringSerializer());
        KafkaOutboxPublisher pub = publisher("127.0.0.1:19092",
                () -> prod, () -> new MockConsumer<>(OffsetResetStrategy.EARLIEST));
        Properties pp = pub.buildProducerProperties();
        Map.of(ProducerConfig.ACKS_CONFIG, "all", ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true,
                ProducerConfig.RETRIES_CONFIG, Integer.MAX_VALUE, ProducerConfig.LINGER_MS_CONFIG, 0,
                ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5, ProducerConfig.MAX_BLOCK_MS_CONFIG, 800,
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 1000).forEach((k, v) -> assertThat(pp.get(k)).isEqualTo(v));
        assertThat(pub.buildConsumerProperties().get(ConsumerConfig.ISOLATION_LEVEL_CONFIG))
                .isEqualTo("read_committed");
        OutboxEvent ev = OutboxTestFixtures.grantEvent(
                "t1", UUID.randomUUID(), 2, "drv_k1", 0, Instant.parse("2026-12-06T12:00:00Z"))
                .transition(42L, OutboxStatus.IN_FLIGHT, "w1", UUID.randomUUID().toString(), Instant.now(),
                        Instant.now().plusSeconds(10), 1, Instant.now(), null, null, null, null, Instant.now());
        assertThat(pub.publish(ev)).isEqualTo(new OutboxPublisher.PublishReceipt(0, 0L));
        ProducerRecord<String, String> sent = prod.history().get(0);
        assertThat(List.of(header(sent, "ce_id"), header(sent, "dataclass"), header(sent, "outbox_sequence_no")))
                .containsExactly(ev.eventId().toString(), "pseudonymous", "42");
        assertThat(header(sent, "mandateid")).startsWith("mnd-");
        assertThat(header(sent, "traceparent")).startsWith("00-");
        pub.close();
        assertThat(prod.closed()).isTrue();
    }

    @Test
    void handlesFencingRetriableTimeoutsAndBlankBootstrapFailClosed() {
        OutboxEvent ev = OutboxTestFixtures.grantEvent(
                "t1", UUID.randomUUID(), 2, "drv_k2", 0, Instant.parse("2026-12-06T12:00:00Z"));
        KafkaOutboxPublisher unconfigured = new KafkaOutboxPublisher(mapper, "", "con-test", 800, 700, 1000, 700, 50L);
        assertThatThrownBy(() -> unconfigured.publish(ev)).isInstanceOf(OutboxPublisher.OutboxPublishException.class);
        assertThat(unconfigured.findPublishedEvent("ev.consent.grant-changed.v1", "k", ev.eventId())).isEmpty();
        MockProducer<String, String> async = new MockProducer<>(
                false, null, new StringSerializer(), new StringSerializer());
        MockProducer<String, String> repl = new MockProducer<>(
                true, null, new StringSerializer(), new StringSerializer());
        AtomicInteger calls = new AtomicInteger();
        KafkaOutboxPublisher pub = publisher("127.0.0.1:19092",
                () -> calls.getAndIncrement() == 0 ? async : repl,
                () -> new MockConsumer<>(OffsetResetStrategy.EARLIEST));
        new Thread(() -> {
            try { Thread.sleep(25L); async.errorNext(new TimeoutException("paused broker")); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        }).start();
        assertThatThrownBy(() -> pub.publish(ev)).isInstanceOf(OutboxPublisher.OutboxPublishException.class)
                .satisfies(ex -> assertThat(
                        ((OutboxPublisher.OutboxPublishException) ex).isBrokerRetriable()).isTrue());
        new Thread(() -> {
            try {
                Thread.sleep(25L);
                async.errorNext(new org.apache.kafka.common.errors.ProducerFencedException("fenced"));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }).start();
        assertThatThrownBy(() -> pub.publish(ev)).isInstanceOf(OutboxPublisher.OutboxPublishException.class);
        assertThat(pub.publish(ev).offset()).isZero();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void scansPartitionTailUsingMurmur2AndDetectsCommittedEvents() {
        String topic = "ev.consent.grant-changed.v1";
        String key = "tr-evpnc-emsp-01:grant-123";
        int idx = Utils.toPositive(Utils.murmur2(key.getBytes(StandardCharsets.UTF_8))) % 3;
        List<PartitionInfo> parts = IntStream.range(0, 3)
                .mapToObj(p -> new PartitionInfo(topic, p, Node.noNode(), new Node[0], new Node[0])).toList();
        TopicPartition tp = new TopicPartition(topic, idx);
        UUID targetId = UUID.randomUUID();
        MockConsumer<String, String> found = tailConsumer(topic, parts, tp, 0L, 2L);
        found.schedulePollTask(() -> {
            found.addRecord(new ConsumerRecord<>(topic, idx, 0L, key, "{}"));
            RecordHeaders h = new RecordHeaders();
            h.add("ce_id", targetId.toString().getBytes(StandardCharsets.UTF_8));
            found.addRecord(new ConsumerRecord<>(topic, idx, 1L, 0L, TimestampType.CREATE_TIME, 0, 0,
                    key, "{\"status\":\"REVOKED\"}", h, Optional.empty()));
        });
        assertThat(withConsumer(found).findPublishedEvent(topic, key, targetId))
                .contains(new OutboxPublisher.PublishReceipt(idx, 1L));
        assertThat(withConsumer(tailConsumer(topic, parts, tp, 5L, 5L))
                .findPublishedEvent(topic, key, targetId)).isEmpty();
        MockConsumer<String, String> failing = tailConsumer(topic, parts, tp, 0L, 1L);
        failing.setPollException(new TimeoutException("paused"));
        assertThatThrownBy(() -> withConsumer(failing).findPublishedEvent(topic, key, targetId))
                .isInstanceOf(OutboxPublisher.OutboxPublishException.class);
    }

    private KafkaOutboxPublisher publisher(String bs, Supplier<Producer<String, String>> pf,
            Supplier<Consumer<String, String>> cf) {
        return new KafkaOutboxPublisher(mapper, bs, "con-test", 800, 700, 1000, 700, pf, cf);
    }

    private KafkaOutboxPublisher withConsumer(MockConsumer<String, String> c) {
        return publisher("127.0.0.1:19092",
                () -> new MockProducer<>(true, null, new StringSerializer(), new StringSerializer()), () -> c);
    }

    private static MockConsumer<String, String> tailConsumer(
            String topic, List<PartitionInfo> parts, TopicPartition tp, long begin, long end) {
        MockConsumer<String, String> c = new MockConsumer<>(OffsetResetStrategy.EARLIEST);
        c.updatePartitions(topic, parts);
        c.updateBeginningOffsets(Map.of(tp, begin));
        c.updateEndOffsets(Map.of(tp, end));
        return c;
    }

    private static String header(ProducerRecord<String, String> r, String k) {
        var h = r.headers().lastHeader(k);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }
}
