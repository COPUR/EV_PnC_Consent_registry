package com.evpnc.consent.registry.propagation;

import java.time.OffsetDateTime;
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

    List<PropagationTaskEntity> findAllByOrderByCreatedSequenceDesc(Pageable pageable);

    List<PropagationTaskEntity> findByStatusInAndNextAttemptAtIsNullOrderByCreatedSequenceAsc(
            Collection<String> statuses, Pageable pageable);

    List<PropagationTaskEntity> findByStatusInAndNextAttemptAtLessThanEqualOrderByCreatedSequenceAsc(
            Collection<String> statuses, OffsetDateTime attemptAt, Pageable pageable);

    List<PropagationTaskEntity> findByStatusInAndHubIdAndNextAttemptAtIsNullOrderByCreatedSequenceAsc(
            Collection<String> statuses, String hubId, Pageable pageable);

    List<PropagationTaskEntity> findByStatusInAndHubIdAndNextAttemptAtLessThanEqualOrderByCreatedSequenceAsc(
            Collection<String> statuses, String hubId, OffsetDateTime attemptAt, Pageable pageable);
}
