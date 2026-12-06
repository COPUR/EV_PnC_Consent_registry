package com.evpnc.consent.registry.outbox;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/** Twelve-Factor Spring configuration wiring outbox repository, Kafka publisher, and relay. */
@Configuration
public class OutboxConfiguration {

    @Bean
    OutboxRepository outboxRepository(Clock clock, @Value("${registry.storage.database-url:}") String databaseUrl,
            @Value("${registry.storage.database-user:}") String databaseUser,
            @Value("${registry.storage.database-password:}") String databasePassword,
            @Value("${registry.storage.database-required:false}") boolean databaseRequired) {
        String url = databaseUrl == null ? "" : databaseUrl.trim();
        if (url.isBlank()) {
            if (databaseRequired) {
                throw new IllegalStateException("DATABASE_URL required when DATABASE_REQUIRED=true");
            }
            return new InMemoryOutboxRepository(clock);
        }
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setUsername(databaseUser == null ? "" : databaseUser.trim());
        cfg.setPassword(databasePassword == null ? "" : databasePassword);
        cfg.setMaximumPoolSize(6);
        cfg.setMinimumIdle(1);
        cfg.setConnectionTimeout(5000L);
        cfg.setPoolName("con-registry-outbox-hikari");
        PostgresOutboxRepository repo = new PostgresOutboxRepository(new HikariDataSource(cfg), clock, true);
        repo.initializeSchema();
        return repo;
    }

    @Bean
    OutboxPublisher outboxPublisher(ObjectMapper om, @Value("${registry.kafka.bootstrap-servers:}") String bs,
            @Value("${registry.kafka.client-id:con-registry-outbox}") String cid,
            @Value("${registry.kafka.max-block-ms:800}") int mb,
            @Value("${registry.kafka.request-timeout-ms:700}") int rt,
            @Value("${registry.kafka.delivery-timeout-ms:1000}") int dt,
            @Value("${registry.kafka.socket-setup-timeout-ms:700}") int st) {
        return new KafkaOutboxPublisher(om, bs, cid, mb, rt, dt, st);
    }

    @Bean
    OutboxRelayService outboxRelayService(OutboxRepository repo, OutboxPublisher pub, Clock clock,
            @Value("${registry.outbox.relay-producers:consent-registry}") String relayProducers,
            @Value("${registry.outbox.relay-enabled:false}") boolean relayEnabled,
            @Value("${registry.outbox.poll-interval-ms:500}") long pollIntervalMs,
            @Value("${registry.outbox.batch-size:20}") int batchSize,
            @Value("${registry.outbox.lease-seconds:10}") int leaseSeconds,
            @Value("${registry.outbox.retry-delay-ms:500}") long retryDelayMs,
            @Value("${registry.outbox.max-retry-delay-ms:5000}") long maxRetryDelayMs) {
        return new OutboxRelayService(repo, pub, clock,
                OutboxSupport.parseCsv(relayProducers, OutboxSupport.PRODUCER_CONSENT_REGISTRY),
                relayEnabled, pollIntervalMs, batchSize, leaseSeconds, retryDelayMs, maxRetryDelayMs);
    }
}
