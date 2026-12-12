package com.evpnc.consent.registry.decision;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link DecisionAuditEntity}.
 */
public interface SpringDataDecisionAuditRepository extends ListCrudRepository<DecisionAuditEntity, UUID> {

    Optional<DecisionAuditEntity> findTopByOrderBySequenceNumberDesc();

    List<DecisionAuditEntity> findAllByOrderBySequenceNumberAsc();
}
