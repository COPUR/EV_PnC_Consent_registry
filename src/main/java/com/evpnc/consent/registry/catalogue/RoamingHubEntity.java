package com.evpnc.consent.registry.catalogue;

import java.time.OffsetDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/**
 * Spring Data JDBC entity for tenant-scoped roaming hub catalogue entries.
 */
@Table("roaming_hubs")
public record RoamingHubEntity(
        @Id @Column("hub_id") String hubId,
        @Column("display_name") String displayName,
        @Column("jurisdiction_country") String jurisdictionCountry,
        @Column("active") boolean active,
        @Column("updated_at") OffsetDateTime updatedAt) {
}
