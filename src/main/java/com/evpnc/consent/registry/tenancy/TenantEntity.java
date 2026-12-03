package com.evpnc.consent.registry.tenancy;

import java.time.OffsetDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity stored in the global {@code registry_global.tenants} table.
 */
@Table("tenants")
public record TenantEntity(
        @Id @Column("tenant_id") String tenantId,
        @Column("schema_name") String schemaName,
        @Column("display_name") String displayName,
        @Column("status") String status,
        @Column("created_at") OffsetDateTime createdAt) {
}
