package com.evpnc.consent.registry.persistence;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes Spring Data JDBC operations inside transactions bound to either the global
 * control-plane schema or a tenant-scoped PostgreSQL schema.
 */
@Component
public class TenantSchemaExecutor {

    private final TenantSchemaManager schemaManager;
    private final TransactionTemplate transactionTemplate;
    private final JdbcTemplate jdbcTemplate;
    private final boolean postgresDatabase;
    private final ThreadLocal<String> activeSchema = new ThreadLocal<>();

    public TenantSchemaExecutor(
            TenantSchemaManager schemaManager,
            PlatformTransactionManager transactionManager,
            JdbcTemplate jdbcTemplate,
            DataSource dataSource) {
        this.schemaManager = Objects.requireNonNull(schemaManager, "schemaManager must not be null");
        this.transactionTemplate = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager must not be null"));
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.postgresDatabase = detectPostgres(Objects.requireNonNull(dataSource, "dataSource must not be null"));
    }

    public <T> T executeInGlobalSchema(Supplier<T> action) {
        return executeInSchema(TenantSchemaNaming.GLOBAL_SCHEMA, action);
    }

    public <T> T executeInTenantSchema(TenantId tenantId, Supplier<T> action) {
        String schemaName = schemaManager.ensureTenantSchema(tenantId);
        return executeInSchema(schemaName, action);
    }

    public void executeInTenantSchemaVoid(TenantId tenantId, Runnable action) {
        executeInTenantSchema(tenantId, () -> {
            action.run();
            return null;
        });
    }

    private <T> T executeInSchema(String schemaName, Supplier<T> action) {
        Objects.requireNonNull(action, "action must not be null");
        TenantSchemaNaming.validateSchemaName(schemaName);
        return transactionTemplate.execute(status -> {
            String previous = activeSchema.get();
            applySchema(schemaName);
            activeSchema.set(schemaName);
            boolean succeeded = false;
            try {
                T result = action.get();
                succeeded = true;
                return result;
            } finally {
                if (previous != null) {
                    activeSchema.set(previous);
                    if (succeeded || !postgresDatabase) {
                        applySchema(previous);
                    }
                } else {
                    activeSchema.remove();
                    if (!postgresDatabase) {
                        applySchema(TenantSchemaNaming.GLOBAL_SCHEMA);
                    }
                }
            }
        });
    }

    boolean isPostgresDatabase() {
        return postgresDatabase;
    }

    String schemaSwitchSql(String schemaName) {
        TenantSchemaNaming.validateSchemaName(schemaName);
        if (postgresDatabase) {
            return "SET LOCAL search_path TO " + schemaName + ", public";
        }
        return "SET SCHEMA " + schemaName;
    }

    private void applySchema(String schemaName) {
        jdbcTemplate.execute(schemaSwitchSql(schemaName));
    }

    private static boolean detectPostgres(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            return product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
        } catch (SQLException ex) {
            throw new IllegalStateException("Unable to inspect JDBC database product metadata", ex);
        }
    }
}
