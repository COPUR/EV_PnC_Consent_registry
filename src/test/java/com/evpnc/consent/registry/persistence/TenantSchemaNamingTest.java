package com.evpnc.consent.registry.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.evpnc.consent.registry.tenancy.TenantId;
import org.junit.jupiter.api.Test;

class TenantSchemaNamingTest {

    @Test
    void derivesDeterministicPostgresSafeSchemaNamesWithin63Chars() {
        TenantId longTenant = TenantId.of("TR-eMSP.Operator-With-Very-Long-Identifier-1234567890-ABCDEFGH");

        String first = TenantSchemaNaming.schemaForTenant(longTenant);
        String second = TenantSchemaNaming.schemaForTenant(longTenant);

        assertThat(first).isEqualTo(second);
        assertThat(first).startsWith("tenant_");
        assertThat(first.length()).isLessThanOrEqualTo(63);
        assertThat(first).matches("^tenant_[a-z0-9_]{1,56}$");
    }

    @Test
    void avoidsCollisionsForTenantsThatNormalizeToSamePrefix() {
        String schemaA = TenantSchemaNaming.schemaForTenant(TenantId.of("Tenant-A"));
        String schemaB = TenantSchemaNaming.schemaForTenant(TenantId.of("tenant_a"));

        assertThat(schemaA).isNotEqualTo(schemaB);
    }

    @Test
    void rejectsUnsafeOrMalformedSchemaNames() {
        TenantSchemaNaming.validateSchemaName(TenantSchemaNaming.GLOBAL_SCHEMA);
        TenantSchemaNaming.validateSchemaName("tenant_valid_1234567890ab");

        assertThatThrownBy(() -> TenantSchemaNaming.validateSchemaName(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TenantSchemaNaming.validateSchemaName("public; DROP TABLE tenants"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TenantSchemaNaming.validateSchemaName("Tenant_Upper"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sanitizesTrailingPunctuationAndKeepsValidPostgresIdentifier() {
        String schema = TenantSchemaNaming.schemaForTenant(TenantId.of("a---.b_c"));
        assertThat(schema).matches("^tenant_a_b_c_[a-f0-9]{12}$");
    }
}
