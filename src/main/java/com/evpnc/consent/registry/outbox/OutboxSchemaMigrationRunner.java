package com.evpnc.consent.registry.outbox;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.DataSourceUtils;

/** Executes versioned SQL migration scripts against the shared Spring {@link DataSource}. */
public final class OutboxSchemaMigrationRunner {

    static final String V1_SCRIPT = "/db/migration/V1__consent_outbox_events.sql";
    static final String V2_SCRIPT = "/db/migration/V2__expand_outbox_aggregate_types.sql";
    private static final Logger log = LoggerFactory.getLogger(OutboxSchemaMigrationRunner.class);

    private OutboxSchemaMigrationRunner() { }

    /** Applies the versioned outbox DDL migration script idempotently inside a transaction. */
    public static void migrate(DataSource dataSource) {
        migrate(dataSource, V1_SCRIPT);
    }

    /** Applies V1 and V2 outbox DDL migrations idempotently inside transactions. */
    public static void migrateAll(DataSource dataSource) {
        migrate(dataSource, V1_SCRIPT);
        migrate(dataSource, V2_SCRIPT);
    }

    static void migrate(DataSource dataSource, String scriptResource) {
        Objects.requireNonNull(dataSource, "dataSource");
        List<String> statements = loadStatements(scriptResource);
        Connection conn = DataSourceUtils.getConnection(dataSource);
        boolean manageTx = !DataSourceUtils.isConnectionTransactional(conn, dataSource);
        boolean prevAuto = true;
        try {
            if (manageTx) {
                prevAuto = conn.getAutoCommit();
                if (prevAuto) { conn.setAutoCommit(false); }
            }
            try (Statement st = conn.createStatement()) {
                for (String sql : statements) { st.execute(sql); }
                if (manageTx) { conn.commit(); }
            } catch (SQLException ex) {
                if (manageTx) { conn.rollback(); }
                throw ex;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed running outbox schema migration " + scriptResource, ex);
        } finally {
            if (manageTx) { restoreAutoCommit(conn, prevAuto); }
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
    }

    static List<String> loadStatements(String scriptResource) {
        try (InputStream in = OutboxSchemaMigrationRunner.class.getResourceAsStream(scriptResource)) {
            if (in == null) {
                throw new IllegalStateException("Missing SQL migration resource: " + scriptResource);
            }
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return Arrays.stream(sql.split(";"))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed reading SQL migration resource " + scriptResource, ex);
        }
    }

    private static void restoreAutoCommit(Connection conn, boolean prev) {
        try {
            if (conn.getAutoCommit() != prev) { conn.setAutoCommit(prev); }
        } catch (SQLException ex) {
            log.warn("Failed restoring JDBC autoCommit after migration: {}", ex.getMessage());
        }
    }
}
