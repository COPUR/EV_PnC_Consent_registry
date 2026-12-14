package com.evpnc.consent.registry.propagation;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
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

    List<PropagationTaskEntity> findByStatusInOrderByCreatedSequenceAsc(
            Collection<String> statuses, Pageable pageable);

    List<PropagationTaskEntity> findByStatusInAndHubIdOrderByCreatedSequenceAsc(
            Collection<String> statuses, String hubId, Pageable pageable);
}
