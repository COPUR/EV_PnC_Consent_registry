package com.evpnc.consent.registry.outbox;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

/** Twelve-Factor Spring configuration wiring shared {@link DataSource}, outbox repository, publisher, and relay. */
@Configuration
public class OutboxConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnExpression("!'${registry.storage.database-url:}'.trim().isEmpty()")
    HikariDataSource primaryDataSource(
            @Value("${registry.storage.database-url:}") String databaseUrl,
            @Value("${registry.storage.database-user:}") String databaseUser,
            @Value("${registry.storage.database-password:}") String databasePassword) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(databaseUrl == null ? "" : databaseUrl.trim());
        cfg.setUsername(databaseUser == null ? "" : databaseUser.trim());
        cfg.setPassword(databasePassword == null ? "" : databasePassword);
        cfg.setMaximumPoolSize(6);
        cfg.setMinimumIdle(1);
        cfg.setConnectionTimeout(5000L);
        cfg.setPoolName("con-registry-primary-hikari");
        return new HikariDataSource(cfg);
    }

    @Bean
    @ConditionalOnBean(DataSource.class)
    PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    @Bean
    OutboxRepository outboxRepository(Clock clock, ObjectProvider<DataSource> dataSourceProvider,
            @Value("${registry.storage.database-required:false}") boolean databaseRequired) {
        DataSource dataSource = dataSourceProvider.getIfAvailable();
        if (dataSource == null || (!databaseRequired && isH2DataSource(dataSource))) {
            if (databaseRequired) {
                throw new IllegalStateException("DATABASE_URL required when DATABASE_REQUIRED=true");
            }
            return new InMemoryOutboxRepository(clock);
        }
        OutboxSchemaMigrationRunner.migrateAll(dataSource);
        return new PostgresOutboxRepository(dataSource, clock);
    }

    private static boolean isH2DataSource(DataSource dataSource) {
        try (var conn = dataSource.getConnection()) {
            var meta = conn.getMetaData();
            return meta != null && "H2".equalsIgnoreCase(meta.getDatabaseProductName());
        } catch (Exception ex) {
            return false;
        }
    }

    @Bean
    OutboxPublisher outboxPublisher(ObjectMapper om, @Value("${registry.kafka.bootstrap-servers:}") String bs,
            @Value("${registry.kafka.client-id:con-registry-outbox}") String cid,
            @Value("${registry.kafka.max-block-ms:800}") int mb,
            @Value("${registry.kafka.request-timeout-ms:700}") int rt,
            @Value("${registry.kafka.delivery-timeout-ms:1000}") int dt,
            @Value("${registry.kafka.socket-setup-timeout-ms:700}") int st,
            @Value("${registry.outbox.tail-scan-limit:200}") long tailScanLimit) {
        return new KafkaOutboxPublisher(om, bs, cid, mb, rt, dt, st, tailScanLimit);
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
