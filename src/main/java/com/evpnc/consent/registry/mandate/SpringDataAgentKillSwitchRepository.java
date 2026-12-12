package com.evpnc.consent.registry.mandate;

import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@link AgentKillSwitchEntity}. */
public interface SpringDataAgentKillSwitchRepository extends ListCrudRepository<AgentKillSwitchEntity, String> {
}
