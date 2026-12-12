package com.evpnc.consent.registry.persistence;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;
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

    private static final Pattern VALID_SQL_IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");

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

    /** Executes an action inside a tenant transaction while holding a cross-pod row lock on {@code lockScope}. */
    public <T> T executeInTenantSchemaLocked(TenantId tenantId, String lockScope, Supplier<T> action) {
        validateIdentifier(lockScope, "lockScope");
        return executeInTenantSchema(tenantId, () -> {
            jdbcTemplate.queryForObject(
                    "SELECT lock_scope FROM tenant_write_locks WHERE lock_scope = ? FOR UPDATE",
                    String.class, lockScope);
            return action.get();
        });
    }

    /** Allocates the next monotonic value from a tenant-scoped database sequence inside the active transaction. */
    public long nextSequenceValue(String sequenceName) {
        Long value = jdbcTemplate.queryForObject(nextSequenceSql(sequenceName), Long.class);
        if (value == null) {
            throw new IllegalStateException("Sequence returned null: " + sequenceName);
        }
        return value;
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

    String nextSequenceSql(String sequenceName) {
        validateIdentifier(sequenceName, "sequenceName");
        return postgresDatabase
                ? "SELECT nextval('" + sequenceName + "')"
                : "SELECT NEXT VALUE FOR " + sequenceName;
    }

    private static void validateIdentifier(String identifier, String label) {
        if (identifier == null || !VALID_SQL_IDENTIFIER.matcher(identifier).matches()) {
            throw new IllegalArgumentException("Invalid SQL " + label + ": " + identifier);
        }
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
