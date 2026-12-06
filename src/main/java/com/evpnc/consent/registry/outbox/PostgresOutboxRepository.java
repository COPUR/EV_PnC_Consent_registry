package com.evpnc.consent.registry.outbox;

import com.zaxxer.hikari.HikariDataSource;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** PostgreSQL {@link OutboxRepository} with advisory-locked DDL, HoL skip-locked claim, and fencing. */
public class PostgresOutboxRepository implements OutboxRepository, AutoCloseable {

    @FunctionalInterface public interface ConnectionSupplier { Connection get() throws SQLException; }
    @FunctionalInterface private interface PsAction<T> { T run(PreparedStatement ps) throws SQLException; }

    private static final Logger log = LoggerFactory.getLogger(PostgresOutboxRepository.class);
    private static final List<String> DDL_STATEMENTS = List.of(
            "SELECT pg_advisory_xact_lock(748291043)",
            "CREATE TABLE IF NOT EXISTS public.consent_outbox_events (outbox_id UUID PRIMARY KEY, sequence_no "
                    + "BIGSERIAL NOT NULL, producer_service VARCHAR(64) NOT NULL CHECK (producer_service IN "
                    + "('consent-registry', 'consent-decision')), tenant_id VARCHAR(64) NOT NULL, aggregate_type "
                    + "VARCHAR(64) NOT NULL CHECK (aggregate_type IN ('CONSENT_GRANT', 'CONSENT_DECISION', "
                    + "'PROPAGATION_TASK')), aggregate_id UUID NOT NULL, aggregate_version BIGINT NOT NULL DEFAULT 1 "
                    + "CHECK (aggregate_version >= 1), driver_ref VARCHAR(128), event_id UUID NOT NULL, event_type "
                    + "VARCHAR(64) NOT NULL, topic VARCHAR(128) NOT NULL, partition_key VARCHAR(256) NOT NULL, "
                    + "payload_json JSONB NOT NULL, headers_json JSONB NOT NULL DEFAULT '{}'::jsonb, correlation_id "
                    + "VARCHAR(128), traceparent VARCHAR(128), status VARCHAR(24) NOT NULL DEFAULT 'PENDING' CHECK "
                    + "(status IN ('PENDING','IN_FLIGHT','PUBLISHED','FAILED','DEAD_LETTER')), worker_id "
                    + "VARCHAR(128), claim_token UUID, claimed_at TIMESTAMPTZ, lease_expires_at TIMESTAMPTZ, "
                    + "attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0), max_attempts INTEGER NOT NULL "
                    + "DEFAULT 0 CHECK (max_attempts >= 0), next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), "
                    + "published_at TIMESTAMPTZ, kafka_partition INTEGER, kafka_offset BIGINT, last_error "
                    + "VARCHAR(512), created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), updated_at TIMESTAMPTZ NOT NULL "
                    + "DEFAULT NOW(), CONSTRAINT uq_consent_outbox_sequence_no UNIQUE (sequence_no), CONSTRAINT "
                    + "uq_consent_outbox_event_id UNIQUE (event_id))",
            "ALTER TABLE public.consent_outbox_events ADD COLUMN IF NOT EXISTS driver_ref VARCHAR(128)",
            "ALTER TABLE public.consent_outbox_events ADD COLUMN IF NOT EXISTS worker_id VARCHAR(128)",
            "CREATE INDEX IF NOT EXISTS idx_outbox_relay_poll ON public.consent_outbox_events (sequence_no ASC) "
                    + "INCLUDE (producer_service, topic, partition_key, status, next_attempt_at, lease_expires_at) "
                    + "WHERE status IN ('PENDING', 'IN_FLIGHT', 'FAILED')",
            "CREATE INDEX IF NOT EXISTS idx_outbox_hol_partition ON public.consent_outbox_events (topic, "
                    + "partition_key, sequence_no ASC) WHERE status IN ('PENDING', 'IN_FLIGHT', 'FAILED')",
            "CREATE INDEX IF NOT EXISTS idx_outbox_tenant_seq ON public.consent_outbox_events "
                    + "(tenant_id, sequence_no DESC)",
            "CREATE INDEX IF NOT EXISTS idx_outbox_tenant_producer_driver ON public.consent_outbox_events "
                    + "(tenant_id, producer_service, driver_ref)",
            "CREATE TABLE IF NOT EXISTS public.processed_outbox_events (consumer_group VARCHAR(128) NOT NULL, "
                    + "event_id UUID NOT NULL, topic VARCHAR(128) NOT NULL, kafka_partition INTEGER NOT NULL, "
                    + "kafka_offset BIGINT NOT NULL, processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), "
                    + "PRIMARY KEY (consumer_group, event_id))");
    private static final String COLUMNS = "outbox_id, sequence_no, producer_service, tenant_id, aggregate_type, "
            + "aggregate_id, aggregate_version, driver_ref, event_id, event_type, topic, partition_key, "
            + "payload_json::text AS payload_json, headers_json::text AS headers_json, correlation_id, traceparent, "
            + "status, worker_id, claim_token, claimed_at, lease_expires_at, attempts, max_attempts, "
            + "next_attempt_at, published_at, kafka_partition, kafka_offset, last_error, created_at, updated_at";
    private static final String INSERT_SQL = "INSERT INTO public.consent_outbox_events (outbox_id, producer_service, "
            + "tenant_id, aggregate_type, aggregate_id, aggregate_version, driver_ref, event_id, event_type, topic, "
            + "partition_key, payload_json, headers_json, correlation_id, traceparent, status, attempts, "
            + "max_attempts, next_attempt_at, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,"
            + "CAST(? AS jsonb),CAST(? AS jsonb),?,?,?,?,?,?,?,?) ON CONFLICT (event_id) DO NOTHING";
    private static final String CLAIM_SQL = "WITH candidates AS (SELECT e.outbox_id FROM public.consent_outbox_events "
            + "e WHERE ((e.status IN ('PENDING', 'FAILED') AND e.next_attempt_at <= ?) OR (e.status = 'IN_FLIGHT' "
            + "AND e.lease_expires_at <= ?)) AND e.producer_service = ANY(?) AND NOT EXISTS (SELECT 1 FROM "
            + "public.consent_outbox_events prev WHERE prev.topic = e.topic AND prev.partition_key = e.partition_key "
            + "AND prev.status IN ('PENDING', 'IN_FLIGHT', 'FAILED') AND prev.sequence_no < e.sequence_no) ORDER BY "
            + "e.sequence_no ASC LIMIT ? FOR UPDATE OF e SKIP LOCKED) UPDATE public.consent_outbox_events target SET "
            + "status = 'IN_FLIGHT', worker_id = ?, claim_token = ?, claimed_at = ?, lease_expires_at = ?, attempts = "
            + "target.attempts + 1, updated_at = ? FROM candidates WHERE target.outbox_id = candidates.outbox_id "
            + "RETURNING target." + COLUMNS;
    private static final String MARK_PUBLISHED_SQL = "UPDATE public.consent_outbox_events SET status = 'PUBLISHED', "
            + "published_at = ?, kafka_partition = ?, kafka_offset = ?, claim_token = NULL, lease_expires_at = NULL, "
            + "worker_id = NULL, last_error = NULL, updated_at = ? WHERE outbox_id = ? AND claim_token = ? "
            + "AND status = 'IN_FLIGHT'";
    private static final String MARK_FAILED_PREFIX = "UPDATE public.consent_outbox_events SET status = CASE WHEN "
            + "max_attempts > 0 AND attempts >= max_attempts THEN 'DEAD_LETTER' ELSE 'FAILED' END, next_attempt_at "
            + "= CASE WHEN max_attempts > 0 AND attempts >= max_attempts THEN ? ELSE ";
    private static final String MARK_FAILED_EXPLICIT_SQL = MARK_FAILED_PREFIX + "? END, claim_token = NULL, "
            + "lease_expires_at = NULL, worker_id = NULL, last_error = ?, updated_at = ? WHERE outbox_id = ? "
            + "AND claim_token = ? AND status = 'IN_FLIGHT'";
    private static final String MARK_FAILED_BACKOFF_SQL = MARK_FAILED_PREFIX
            + "? + (LEAST(5000, 500 * POWER(2, LEAST(GREATEST(attempts - 1, 0), 4))) * INTERVAL '1 millisecond') "
            + "END, claim_token = NULL, lease_expires_at = NULL, worker_id = NULL, last_error = ?, updated_at = ? "
            + "WHERE outbox_id = ? AND claim_token = ? AND status = 'IN_FLIGHT'";
    private static final String RELEASE_SQL = "UPDATE public.consent_outbox_events SET status = 'PENDING', attempts = "
            + "GREATEST(0, attempts - 1), next_attempt_at = ?, worker_id = NULL, claim_token = NULL, claimed_at = "
            + "NULL, lease_expires_at = NULL, updated_at = ? WHERE outbox_id = ? AND claim_token = ? "
            + "AND status = 'IN_FLIGHT'";
    private static final String RECOVER_SQL = "UPDATE public.consent_outbox_events SET status = 'PENDING', worker_id "
            + "= NULL, claim_token = NULL, lease_expires_at = NULL, next_attempt_at = ?, updated_at = ? WHERE "
            + "producer_service = ANY(?) AND status = 'IN_FLIGHT' AND (worker_id = ? OR lease_expires_at <= ?)";

    private final ConnectionSupplier connectionSupplier;
    private final Clock clock;
    private final HikariDataSource ownedDataSource;

    public PostgresOutboxRepository(DataSource ds, Clock c) {
        this(Objects.requireNonNull(ds)::getConnection, c, null);
    }
    public PostgresOutboxRepository(HikariDataSource ds, Clock c, boolean owns) {
        this(Objects.requireNonNull(ds)::getConnection, c, owns ? ds : null);
    }
    public PostgresOutboxRepository(ConnectionSupplier supplier, Clock clock) { this(supplier, clock, null); }
    private PostgresOutboxRepository(ConnectionSupplier supplier, Clock clock, HikariDataSource owned) {
        this.connectionSupplier = Objects.requireNonNull(supplier, "connectionSupplier");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ownedDataSource = owned;
    }

    public void initializeSchema() {
        try (Connection conn = connectionSupplier.get()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                for (String ddl : DDL_STATEMENTS) { st.execute(ddl); }
                conn.commit();
            } catch (SQLException ex) { conn.rollback(); throw ex; }
            finally { restoreAutoCommit(conn, prevAuto); }
        } catch (SQLException ex) { throw new IllegalStateException("Failed initializing outbox schema", ex); }
    }

    @Override public boolean insertIdempotent(OutboxEvent e) {
        Objects.requireNonNull(e, "event");
        return execUpdate(INSERT_SQL, "Failed inserting outbox event", e.outboxId(), e.producerService(),
                e.tenantId(), e.aggregateType(), e.aggregateId(), e.aggregateVersion(), e.driverRef(), e.eventId(),
                e.eventType(), e.topic(), e.partitionKey(), e.payloadJson(), e.headersJson(), e.correlationId(),
                e.traceparent(), e.status().name(), e.attempts(), e.maxAttempts(), Timestamp.from(e.nextAttemptAt()),
                Timestamp.from(e.createdAt()), Timestamp.from(e.updatedAt()));
    }

    @Override public List<OutboxEvent> claimBatch(
            List<String> producers, int batchSize, Duration lease, String workerId, String claimToken) {
        if (batchSize <= 0 || producers == null || producers.isEmpty()) { return List.of(); }
        Instant now = clock.instant();
        Timestamp nowTs = Timestamp.from(now);
        List<OutboxEvent> rows = new ArrayList<>(withStatement(CLAIM_SQL, "Failed claiming outbox batch",
                Arrays.asList(nowTs, nowTs, producers.toArray(String[]::new), batchSize,
                        Objects.requireNonNull(workerId), toClaimUuid(claimToken), nowTs,
                        Timestamp.from(now.plus(Objects.requireNonNull(lease))), nowTs),
                PostgresOutboxRepository::readEvents));
        rows.sort(Comparator.comparingLong(OutboxEvent::sequenceNo));
        return List.copyOf(rows);
    }

    @Override public boolean markPublished(UUID outboxId, String claimToken, int part, long offset, Instant pubAt) {
        Timestamp ts = Timestamp.from(pubAt != null ? pubAt : clock.instant());
        return execUpdate(MARK_PUBLISHED_SQL, "Failed marking PUBLISHED",
                ts, part, offset, ts, Objects.requireNonNull(outboxId), toClaimUuid(claimToken));
    }

    @Override public boolean markFailed(UUID outboxId, String claimToken, String error, Instant nextAt) {
        Timestamp nowTs = Timestamp.from(clock.instant());
        return execUpdate(nextAt != null ? MARK_FAILED_EXPLICIT_SQL : MARK_FAILED_BACKOFF_SQL,
                "Failed marking FAILED", nowTs, nextAt != null ? Timestamp.from(nextAt) : nowTs,
                OutboxSupport.sanitizeError(error), nowTs, Objects.requireNonNull(outboxId), toClaimUuid(claimToken));
    }

    @Override public boolean releaseUnattemptedToPending(UUID outboxId, String claimToken, Instant nextAt) {
        Instant now = clock.instant();
        return execUpdate(RELEASE_SQL, "Failed releasing unattempted event",
                Timestamp.from(nextAt != null ? nextAt : now), Timestamp.from(now),
                Objects.requireNonNull(outboxId), toClaimUuid(claimToken));
    }

    @Override public int recoverInterruptedInFlight(List<String> producers, String workerId) {
        if (producers == null || producers.isEmpty()) { return 0; }
        Timestamp now = Timestamp.from(clock.instant());
        return withStatement(RECOVER_SQL, "Failed recovering IN_FLIGHT rows",
                Arrays.asList(now, now, producers.toArray(String[]::new), workerId == null ? "" : workerId, now),
                PreparedStatement::executeUpdate);
    }

    @Override public List<OutboxEvent> findEvents(String tenantId, List<String> producers, String topic,
            List<OutboxStatus> statuses, UUID aggregateId, String driverRef, int limit) {
        List<Object> params = new ArrayList<>();
        String where = buildFilterClause(tenantId, producers, topic, statuses, aggregateId, driverRef, params);
        params.add(Math.max(1, Math.min(limit, 500)));
        return withStatement("SELECT " + COLUMNS + " FROM public.consent_outbox_events WHERE " + where
                + " ORDER BY sequence_no ASC LIMIT ?", "Failed querying events", params,
                PostgresOutboxRepository::readEvents);
    }

    @Override public OutboxStatusSummary getStatusSummary(
            String tenantId, List<String> producers, UUID aggregateId, String driverRef) {
        List<Object> params = new ArrayList<>();
        String where = buildFilterClause(tenantId, producers, null, null, aggregateId, driverRef, params);
        return withStatement("SELECT status, COUNT(*) AS cnt FROM public.consent_outbox_events WHERE " + where
                + " GROUP BY status", "Failed computing status summary", params, ps -> {
            Map<OutboxStatus, Long> c = new EnumMap<>(OutboxStatus.class);
            try (ResultSet r = ps.executeQuery()) {
                while (r.next()) { c.merge(OutboxStatus.valueOf(r.getString("status")), r.getLong("cnt"), Long::sum); }
            }
            long p = c.getOrDefault(OutboxStatus.PENDING, 0L);
            long i = c.getOrDefault(OutboxStatus.IN_FLIGHT, 0L);
            long f = c.getOrDefault(OutboxStatus.FAILED, 0L);
            return new OutboxStatusSummary(p, i, f, c.getOrDefault(OutboxStatus.DEAD_LETTER, 0L),
                    c.getOrDefault(OutboxStatus.PUBLISHED, 0L), p + i + f);
        });
    }

    @Override public void close() { if (ownedDataSource != null) { ownedDataSource.close(); } }
    private boolean execUpdate(String sql, String ctx, Object... params) {
        return withStatement(sql, ctx, Arrays.asList(params), ps -> ps.executeUpdate() > 0);
    }

    private <T> T withStatement(String sql, String errCtx, List<Object> params, PsAction<T> action) {
        List<Array> arrays = new ArrayList<>();
        try (Connection conn = connectionSupplier.get(); PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                Object val = params.get(i);
                if (val instanceof String[] strArr) {
                    Array sqlArr = conn.createArrayOf("varchar", strArr);
                    arrays.add(sqlArr);
                    ps.setArray(i + 1, sqlArr);
                } else { ps.setObject(i + 1, val); }
            }
            return action.run(ps);
        } catch (SQLException ex) { throw new IllegalStateException(errCtx, ex); }
        finally { arrays.forEach(PostgresOutboxRepository::freeArrayQuietly); }
    }

    private static List<OutboxEvent> readEvents(PreparedStatement ps) throws SQLException {
        List<OutboxEvent> rows = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) { while (rs.next()) { rows.add(mapRow(rs)); } }
        return List.copyOf(rows);
    }

    private static String buildFilterClause(String tenantId, List<String> producers, String topic,
            List<OutboxStatus> statuses, UUID aggregateId, String driverRef, List<Object> params) {
        StringBuilder w = new StringBuilder("tenant_id = ?");
        params.add(Objects.requireNonNull(tenantId, "tenantId"));
        if (producers != null && !producers.isEmpty()) {
            w.append(" AND producer_service = ANY(?)"); params.add(producers.toArray(String[]::new));
        }
        if (topic != null && !topic.isBlank()) { w.append(" AND topic = ?"); params.add(topic.trim()); }
        if (statuses != null && !statuses.isEmpty()) {
            w.append(" AND status = ANY(?)");
            params.add(statuses.stream().map(OutboxStatus::name).toArray(String[]::new));
        }
        if (aggregateId != null) { w.append(" AND aggregate_id = ?"); params.add(aggregateId); }
        if (driverRef != null && !driverRef.isBlank()) {
            w.append(" AND driver_ref = ?"); params.add(driverRef.trim());
        }
        return w.toString();
    }

    private static OutboxEvent mapRow(ResultSet rs) throws SQLException {
        UUID claimUuid = uuid(rs, "claim_token");
        Object part = rs.getObject("kafka_partition");
        Object off = rs.getObject("kafka_offset");
        return new OutboxEvent(uuid(rs, "outbox_id"), rs.getLong("sequence_no"), rs.getString("producer_service"),
                rs.getString("tenant_id"), rs.getString("aggregate_type"), uuid(rs, "aggregate_id"),
                rs.getLong("aggregate_version"), rs.getString("driver_ref"), uuid(rs, "event_id"),
                rs.getString("event_type"), rs.getString("topic"), rs.getString("partition_key"),
                rs.getString("payload_json"), rs.getString("headers_json"), rs.getString("correlation_id"),
                rs.getString("traceparent"), OutboxStatus.valueOf(rs.getString("status")), rs.getString("worker_id"),
                claimUuid != null ? claimUuid.toString() : null, ts(rs, "claimed_at"), ts(rs, "lease_expires_at"),
                rs.getInt("attempts"), rs.getInt("max_attempts"), ts(rs, "next_attempt_at"), ts(rs, "published_at"),
                part == null ? null : ((Number) part).intValue(), off == null ? null : ((Number) off).longValue(),
                rs.getString("last_error"), ts(rs, "created_at"), ts(rs, "updated_at"));
    }

    private static UUID uuid(ResultSet rs, String col) throws SQLException {
        Object v = rs.getObject(col);
        return v == null ? null : (v instanceof UUID u ? u : UUID.fromString(String.valueOf(v).trim()));
    }
    private static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }
    private static UUID toClaimUuid(String claimToken) {
        Objects.requireNonNull(claimToken, "claimToken");
        try { return UUID.fromString(claimToken.trim()); }
        catch (IllegalArgumentException ex) { return DeterministicEventId.fromCanonical("claim|" + claimToken); }
    }
    private static void restoreAutoCommit(Connection conn, boolean prev) {
        try { if (conn.getAutoCommit() != prev) { conn.setAutoCommit(prev); } }
        catch (SQLException ex) { log.warn("Failed restoring JDBC autoCommit: {}", ex.getMessage()); }
    }
    private static void freeArrayQuietly(Array array) {
        if (array != null) {
            try { array.free(); } catch (SQLException ex) { log.debug("Failed freeing array: {}", ex.getMessage()); }
        }
    }
}
