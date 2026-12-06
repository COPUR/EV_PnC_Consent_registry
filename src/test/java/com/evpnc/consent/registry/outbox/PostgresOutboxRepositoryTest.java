package com.evpnc.consent.registry.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PostgresOutboxRepositoryTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void initializesSchemaWithAdvisoryLockAndExecutesOutboxOperations() {
        List<String> sqlLog = new ArrayList<>();
        AtomicBoolean ac = new AtomicBoolean(true);
        AtomicBoolean com = new AtomicBoolean(false);
        AtomicBoolean rb = new AtomicBoolean(false);
        AtomicInteger frees = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        AtomicInteger mode = new AtomicInteger(0);
        UUID id1 = UUID.randomUUID();
        UUID id2 = UUID.randomUUID();
        UUID aggId = UUID.randomUUID();
        UUID claimUuid = UUID.randomUUID();
        Instant now = CLOCK.instant();
        List<Map<String, Object>> rows = List.of(row(id2, 20L, aggId, claimUuid, now),
                row(id1, 10L, aggId, claimUuid, now));
        List<Map<String, Object>> sumRows = List.of(Map.of("status", "PENDING", "cnt", 2L),
                Map.of("status", "IN_FLIGHT", "cnt", 1L), Map.of("status", "FAILED", "cnt", 3L),
                Map.of("status", "DEAD_LETTER", "cnt", 1L), Map.of("status", "PUBLISHED", "cnt", 5L));
        DataSource ds = stubDataSource(sqlLog, ac, com, rb, frees, closes, rows, sumRows, mode, false);
        OutboxSchemaMigrationRunner.migrate(ds);
        PostgresOutboxRepository repo = new PostgresOutboxRepository(ds, CLOCK);
        assertThat(List.of(com.get(), ac.get(), rb.get())).containsExactly(true, true, false);
        assertThat(sqlLog).hasSize(9);
        assertThat(sqlLog.get(0)).contains("pg_advisory_xact_lock(748291043)");
        assertThat(sqlLog.get(1)).contains("public.consent_outbox_events").contains("driver_ref VARCHAR(128)")
                .contains("max_attempts INTEGER NOT NULL DEFAULT 0 CHECK (max_attempts >= 0)");
        assertThat(sqlLog.get(7)).contains("idx_outbox_tenant_producer_driver");
        assertThat(repo.insertIdempotent(OutboxTestFixtures.grantEvent("t1", aggId, 2, "drv_pg_1", 0, now))).isTrue();
        assertThat(sqlLog.getLast()).contains("ON CONFLICT (event_id) DO NOTHING");
        mode.set(1);
        assertThat(repo.claimBatch(List.of("consent-registry"), 10, Duration.ofSeconds(10), "w1",
                claimUuid.toString())).extracting(OutboxEvent::sequenceNo).containsExactly(10L, 20L);
        assertThat(sqlLog.getLast()).contains("FOR UPDATE OF e SKIP LOCKED").contains("NOT EXISTS");
        assertThat(sqlLog.getLast()).contains("RETURNING target.outbox_id");
        assertThat(repo.markPublished(id1, claimUuid.toString(), 0, 42L, now)).isTrue();
        assertThat(repo.markFailed(id1, claimUuid.toString(), "timeout", now.plusSeconds(1))).isTrue();
        assertThat(repo.markFailed(id1, "non-uuid-claim", "timeout", null)).isTrue();
        assertThat(repo.releaseUnattemptedToPending(id2, claimUuid.toString(), null)).isTrue();
        assertThat(repo.recoverInterruptedInFlight(List.of("consent-registry"), "w1")).isEqualTo(1);
        assertThat(repo.recoverInterruptedInFlight(List.of(), "w1")).isZero();
        assertThat(repo.findEvents("t1", List.of("consent-registry"), "ev.consent.grant-changed.v1",
                List.of(OutboxStatus.IN_FLIGHT), aggId, "drv_pg_1", 25)).hasSize(2);
        assertThat(sqlLog.getLast()).contains("ORDER BY sequence_no ASC LIMIT ?");
        mode.set(2);
        var sum = repo.getStatusSummary("t1", List.of("consent-registry"), aggId, "drv_pg_1");
        assertThat(List.of(sum.pendingCount(), sum.inFlightCount(), sum.failedCount(),
                sum.deadLetterCount(), sum.publishedCount(), sum.unpublishedCount()))
                .containsExactly(2L, 1L, 3L, 1L, 5L, 6L);
        assertThat(frees.get()).isGreaterThanOrEqualTo(5);

        int closesBeforeTx = closes.get();
        Connection txConn = stubConn(sqlLog, ac, com, rb, frees, closes, rows, sumRows, mode, false);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.bindResource(ds, new ConnectionHolder(txConn));
        try {
            assertThat(repo.insertIdempotent(
                    OutboxTestFixtures.grantEvent("t1", aggId, 3, "drv_pg_1", 0, now))).isTrue();
            assertThat(closes.get()).isEqualTo(closesBeforeTx);
        } finally {
            TransactionSynchronizationManager.unbindResource(ds);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void handlesSqlExceptionsAndConfigurationFallbackSafely() {
        AtomicBoolean rb = new AtomicBoolean(false);
        DataSource failingDs = stubDataSource(new ArrayList<>(), new AtomicBoolean(true), new AtomicBoolean(false), rb,
                new AtomicInteger(), new AtomicInteger(), List.of(), List.of(), new AtomicInteger(), true);
        assertThatThrownBy(() -> OutboxSchemaMigrationRunner.migrate(failingDs))
                .isInstanceOf(IllegalStateException.class);
        assertThat(rb.get()).isTrue();
        assertThatThrownBy(() -> OutboxSchemaMigrationRunner.migrate(failingDs, "/db/migration/missing.sql"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Missing SQL migration resource");

        OutboxConfiguration cfg = new OutboxConfiguration();
        StaticListableBeanFactory emptyBeans = new StaticListableBeanFactory();
        assertThat(cfg.outboxRepository(CLOCK, emptyBeans.getBeanProvider(DataSource.class), false))
                .isInstanceOf(InMemoryOutboxRepository.class);
        assertThatThrownBy(() -> cfg.outboxRepository(CLOCK, emptyBeans.getBeanProvider(DataSource.class), true))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DATABASE_REQUIRED=true");

        DataSource workingDs = stubDataSource(new ArrayList<>(), new AtomicBoolean(true), new AtomicBoolean(false),
                new AtomicBoolean(false), new AtomicInteger(), new AtomicInteger(), List.of(), List.of(),
                new AtomicInteger(), false);
        StaticListableBeanFactory withDs = new StaticListableBeanFactory();
        withDs.addBean("primaryDataSource", workingDs);
        assertThat(cfg.outboxRepository(CLOCK, withDs.getBeanProvider(DataSource.class), false))
                .isInstanceOf(PostgresOutboxRepository.class);
        assertThat(cfg.transactionManager(workingDs)).isInstanceOf(DataSourceTransactionManager.class);
    }

    private static Map<String, Object> row(UUID id, long seq, UUID aggId, UUID claimUuid, Instant now) {
        Map<String, Object> m = new HashMap<>();
        Object[] kv = {"outbox_id", id, "sequence_no", seq, "producer_service", "consent-registry",
                "tenant_id", "t1", "aggregate_type", "CONSENT_GRANT", "aggregate_id", aggId, "aggregate_version", 2L,
                "driver_ref", "drv_pg_1", "event_id", UUID.randomUUID(), "event_type", "RoamingGrantRevoked",
                "topic", "ev.consent.grant-changed.v1", "partition_key", "t1:" + aggId, "payload_json", "{}",
                "headers_json", "{}", "correlation_id", "corr-1", "status", "IN_FLIGHT", "worker_id", "w1",
                "traceparent", "00-11111111111111111111111111111111-1111111111111111-01", "claim_token", claimUuid,
                "claimed_at", Timestamp.from(now), "lease_expires_at", Timestamp.from(now.plusSeconds(10)),
                "attempts", 1, "max_attempts", 0, "next_attempt_at", Timestamp.from(now),
                "created_at", Timestamp.from(now), "updated_at", Timestamp.from(now)};
        for (int i = 0; i < kv.length; i += 2) { m.put((String) kv[i], kv[i + 1]); }
        return m;
    }

    private static DataSource stubDataSource(List<String> sqlLog, AtomicBoolean ac, AtomicBoolean com,
            AtomicBoolean rb, AtomicInteger frees, AtomicInteger closes, List<Map<String, Object>> eventRows,
            List<Map<String, Object>> sumRows, AtomicInteger mode, boolean fail) {
        return proxy(DataSource.class, (p, m, a) -> "getConnection".equals(m.getName())
                ? stubConn(sqlLog, ac, com, rb, frees, closes, eventRows, sumRows, mode, fail)
                : def(m.getReturnType()));
    }

    private static Connection stubConn(List<String> sqlLog, AtomicBoolean ac, AtomicBoolean com, AtomicBoolean rb,
            AtomicInteger frees, AtomicInteger closes, List<Map<String, Object>> eventRows,
            List<Map<String, Object>> sumRows, AtomicInteger mode, boolean fail) {
        Statement st = proxy(Statement.class, (p, m, a) -> "execute".equals(m.getName())
                ? (fail ? throwSql("DDL err") : addSql(sqlLog, String.valueOf(a[0]))) : def(m.getReturnType()));
        Array arr = proxy(Array.class, (p, m, a) -> {
            if ("free".equals(m.getName())) { frees.incrementAndGet(); }
            return def(m.getReturnType());
        });
        PreparedStatement ps = proxy(PreparedStatement.class, (p, m, a) -> switch (m.getName()) {
            case "executeUpdate" -> fail ? throwSql("update err") : 1;
            case "executeQuery" ->
                    fail ? throwSql("query err") : stubRs(mode.get() == 2 ? sumRows : eventRows);
            default -> def(m.getReturnType());
        });
        return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
            case "getAutoCommit" -> ac.get();
            case "setAutoCommit" -> { ac.set((Boolean) a[0]); yield null; }
            case "commit" -> { com.set(true); yield null; }
            case "rollback" -> { rb.set(true); yield null; }
            case "close" -> { closes.incrementAndGet(); yield null; }
            case "createStatement" -> st;
            case "createArrayOf" -> arr;
            case "prepareStatement" -> { sqlLog.add(String.valueOf(a[0])); yield ps; }
            default -> def(m.getReturnType());
        });
    }

    private static ResultSet stubRs(List<Map<String, Object>> rows) {
        AtomicInteger cur = new AtomicInteger(-1);
        return proxy(ResultSet.class, (p, m, a) -> {
            if ("next".equals(m.getName())) {
                return cur.incrementAndGet() < rows.size();
            }
            if (a == null || a.length == 0 || cur.get() < 0 || cur.get() >= rows.size()) {
                return def(m.getReturnType());
            }
            Object val = rows.get(cur.get()).get(String.valueOf(a[0]));
            return switch (m.getName()) {
                case "getString" -> val == null ? null : String.valueOf(val);
                case "getLong" -> val == null ? 0L : ((Number) val).longValue();
                case "getInt" -> val == null ? 0 : ((Number) val).intValue();
                case "getTimestamp" -> (Timestamp) val;
                case "getObject" -> val;
                default -> def(m.getReturnType());
            };
        });
    }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> t, InvocationHandler h) {
        return (T) Proxy.newProxyInstance(t.getClassLoader(), new Class<?>[] {t}, h);
    }
    private static boolean addSql(List<String> log, String s) { log.add(s); return true; }
    private static <T> T throwSql(String msg) throws SQLException { throw new SQLException(msg); }
    private static Object def(Class<?> t) {
        if (t == boolean.class) {
            return Boolean.FALSE;
        }
        if (t == int.class) {
            return Integer.valueOf(0);
        }
        if (t == long.class) {
            return Long.valueOf(0L);
        }
        return null;
    }
}
