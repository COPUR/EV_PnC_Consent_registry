package com.evpnc.consent.registry.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class TenantSchemaExecutorTest {

    @Test
    void usesPostgresSetLocalSearchPathAndHandlesNestedRestoration() {
        List<String> executedSql = new ArrayList<>();
        TenantId tenantA = TenantId.of("pg-tenant-a");
        TenantId tenantB = TenantId.of("pg-tenant-b");
        String schemaA = TenantSchemaNaming.schemaForTenant(tenantA);
        String schemaB = TenantSchemaNaming.schemaForTenant(tenantB);

        TenantSchemaExecutor executor = new TenantSchemaExecutor(
                stubSchemaManager(),
                stubTransactionManager(),
                recordingJdbcTemplate(executedSql),
                fakeDataSource("PostgreSQL", null));

        assertThat(executor.isPostgresDatabase()).isTrue();
        assertThat(executor.schemaSwitchSql(schemaA)).isEqualTo("SET LOCAL search_path TO " + schemaA + ", public");

        String result = executor.executeInTenantSchema(tenantA, () ->
                executor.executeInTenantSchema(tenantB, () -> "nested-ok"));

        assertThat(result).isEqualTo("nested-ok");
        assertThat(executedSql).containsExactly(
                "SET LOCAL search_path TO " + schemaA + ", public",
                "SET LOCAL search_path TO " + schemaB + ", public",
                "SET LOCAL search_path TO " + schemaA + ", public");
    }

    @Test
    void skipsPostgresSchemaRestoreWhenNestedActionFails() {
        List<String> executedSql = new ArrayList<>();
        TenantId tenantA = TenantId.of("pg-fail-a");
        TenantId tenantB = TenantId.of("pg-fail-b");
        String schemaA = TenantSchemaNaming.schemaForTenant(tenantA);
        String schemaB = TenantSchemaNaming.schemaForTenant(tenantB);

        TenantSchemaExecutor executor = new TenantSchemaExecutor(
                stubSchemaManager(),
                stubTransactionManager(),
                recordingJdbcTemplate(executedSql),
                fakeDataSource("PostgreSQL", null));

        assertThatThrownBy(() -> executor.executeInTenantSchema(tenantA, () ->
                executor.executeInTenantSchema(tenantB, () -> {
                    throw new IllegalStateException("boom");
                })))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");

        assertThat(executedSql).containsExactly(
                "SET LOCAL search_path TO " + schemaA + ", public",
                "SET LOCAL search_path TO " + schemaB + ", public");
    }

    @Test
    void usesSetSchemaAndRestoresGlobalAndNestedSchemasOnH2() {
        List<String> executedSql = new ArrayList<>();
        TenantId tenantA = TenantId.of("h2-tenant-a");
        TenantId tenantB = TenantId.of("h2-tenant-b");
        String schemaA = TenantSchemaNaming.schemaForTenant(tenantA);
        String schemaB = TenantSchemaNaming.schemaForTenant(tenantB);

        TenantSchemaExecutor executor = new TenantSchemaExecutor(
                stubSchemaManager(),
                stubTransactionManager(),
                recordingJdbcTemplate(executedSql),
                fakeDataSource("H2", null));

        assertThat(executor.isPostgresDatabase()).isFalse();
        executor.executeInTenantSchemaVoid(tenantA, () ->
                assertThatThrownBy(() -> executor.executeInTenantSchema(tenantB, () -> {
                    throw new IllegalArgumentException("inner-error");
                })).isInstanceOf(IllegalArgumentException.class));

        assertThat(executedSql).containsExactly(
                "SET SCHEMA " + schemaA,
                "SET SCHEMA " + schemaB,
                "SET SCHEMA " + schemaA,
                "SET SCHEMA " + TenantSchemaNaming.GLOBAL_SCHEMA);
    }

    @Test
    void failsFastWhenDatabaseMetadataCannotBeInspected() {
        assertThatThrownBy(() -> new TenantSchemaExecutor(
                stubSchemaManager(),
                stubTransactionManager(),
                recordingJdbcTemplate(new ArrayList<>()),
                fakeDataSource(null, new SQLException("connection failed"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JDBC database product metadata");
    }

    private static TenantSchemaManager stubSchemaManager() {
        return new TenantSchemaManager(fakeDataSource("H2", null)) {
            @Override
            public String ensureTenantSchema(TenantId tenantId) {
                return TenantSchemaNaming.schemaForTenant(tenantId);
            }
        };
    }

    private static JdbcTemplate recordingJdbcTemplate(List<String> executedSql) {
        return new JdbcTemplate() {
            @Override
            public void execute(String sql) {
                executedSql.add(sql);
            }
        };
    }

    private static PlatformTransactionManager stubTransactionManager() {
        return new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
                // No-op stub for unit testing schema switch sequencing.
            }

            @Override
            public void rollback(TransactionStatus status) {
                // No-op stub for unit testing schema switch sequencing.
            }
        };
    }

    private static DataSource fakeDataSource(String productName, SQLException error) {
        DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(
                DatabaseMetaData.class.getClassLoader(),
                new Class<?>[] {DatabaseMetaData.class},
                (proxy, method, args) -> {
                    if ("getDatabaseProductName".equals(method.getName())) {
                        return productName;
                    }
                    return null;
                });
        Connection connection = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if ("getMetaData".equals(method.getName())) {
                        return metaData;
                    }
                    return null;
                });
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        if (error != null) {
                            throw error;
                        }
                        return connection;
                    }
                    return null;
                });
    }
}
