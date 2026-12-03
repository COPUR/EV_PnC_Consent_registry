package com.evpnc.consent.registry.persistence;

import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.stereotype.Component;

/**
 * Lazily provisions and Flyway-migrates dedicated PostgreSQL schemas per tenant.
 */
@Component
public class TenantSchemaManager {

    private static final String TENANT_MIGRATION_LOCATION = "classpath:db/migration/tenant";

    private final DataSource dataSource;
    private final ConcurrentMap<String, Boolean> migratedSchemas = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Object> schemaLocks = new ConcurrentHashMap<>();

    public TenantSchemaManager(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
    }

    public String ensureTenantSchema(TenantId tenantId) {
        String schemaName = TenantSchemaNaming.schemaForTenant(tenantId);
        if (migratedSchemas.containsKey(schemaName)) {
            return schemaName;
        }
        Object lock = schemaLocks.computeIfAbsent(schemaName, ignored -> new Object());
        synchronized (lock) {
            if (!migratedSchemas.containsKey(schemaName)) {
                Flyway.configure()
                        .dataSource(dataSource)
                        .schemas(schemaName)
                        .defaultSchema(schemaName)
                        .createSchemas(true)
                        .locations(TENANT_MIGRATION_LOCATION)
                        .load()
                        .migrate();
                migratedSchemas.put(schemaName, Boolean.TRUE);
            }
        }
        return schemaName;
    }

    public boolean isSchemaMigrated(TenantId tenantId) {
        return migratedSchemas.containsKey(TenantSchemaNaming.schemaForTenant(tenantId));
    }
}
