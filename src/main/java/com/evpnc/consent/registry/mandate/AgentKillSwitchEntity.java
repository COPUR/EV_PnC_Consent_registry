package com.evpnc.consent.registry.mandate;

import java.time.OffsetDateTime;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC entity for tenant-scoped per-agent kill switch state. */
@Table("agent_kill_switches")
public record AgentKillSwitchEntity(
        @Id @Column("agent_id") String agentId, @Column("enabled") boolean enabled,
        @Column("reason") String reason, @Column("updated_at") OffsetDateTime updatedAt) {
}
