package com.evpnc.consent.registry.propagation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link PropagationTaskEntity}.
 */
public interface SpringDataPropagationRepository extends ListCrudRepository<PropagationTaskEntity, UUID> {

    Optional<PropagationTaskEntity> findFirstByGrantIdAndGrantVersionOrderByCreatedSequenceAsc(
            UUID grantId, int grantVersion);

    Optional<PropagationTaskEntity> findByGrantIdAndGrantVersionAndHubId(UUID grantId, int grantVersion, String hubId);

    Optional<PropagationTaskEntity> findFirstByDriverRefAndPurposeCodeAndHubIdAndCorrelationIdOrderByCreatedSequenceAsc(
            String driverRef, String purposeCode, String hubId, String correlationId);

    List<PropagationTaskEntity> findAllByOrderByCreatedSequenceAsc();

    Optional<PropagationTaskEntity> findTopByOrderByCreatedSequenceDesc();
}
