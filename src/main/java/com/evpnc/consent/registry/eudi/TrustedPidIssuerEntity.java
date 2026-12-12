package com.evpnc.consent.registry.eudi;

import java.time.OffsetDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC row for {@code trusted_pid_issuers}. */
@Table("trusted_pid_issuers")
public record TrustedPidIssuerEntity(
        @Id @Column("issuer_id") String issuerId,
        @Column("display_name") String displayName,
        @Column("public_jwk_json") String publicJwkJson,
        @Column("jwk_thumbprint") String jwkThumbprint,
        @Column("assurance_level") String assuranceLevel,
        @Column("active") boolean active,
        @Column("updated_at") OffsetDateTime updatedAt) {
}
