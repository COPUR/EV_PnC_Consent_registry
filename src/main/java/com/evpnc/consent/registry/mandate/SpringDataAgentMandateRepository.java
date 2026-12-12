package com.evpnc.consent.registry.mandate;

import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@link AgentMandateEntity}. */
public interface SpringDataAgentMandateRepository extends ListCrudRepository<AgentMandateEntity, UUID> {
}
