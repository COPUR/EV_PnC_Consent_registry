package com.evpnc.consent.registry.propagation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link PropagationTaskEntity}.
 */
public interface SpringDataPropagationRepository extends ListCrudRepository<PropagationTaskEntity, UUID> {

    Optional<PropagationTaskEntity> findByGrantIdAndGrantVersion(UUID grantId, int grantVersion);

    List<PropagationTaskEntity> findAllByOrderByCreatedSequenceAsc();

    Optional<PropagationTaskEntity> findTopByOrderByCreatedSequenceDesc();
}
