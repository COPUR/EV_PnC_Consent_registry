package com.evpnc.consent.registry.grants;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link ConsentGrantEntity}.
 */
public interface SpringDataGrantRepository extends ListCrudRepository<ConsentGrantEntity, UUID> {

    List<ConsentGrantEntity> findAllByOrderByCreatedSequenceDesc();

    List<ConsentGrantEntity> findByDriverRefAndHubIdOrderByCreatedSequenceDesc(
            String driverRef,
            String hubId);

    List<ConsentGrantEntity> findByDriverRefAndHubIdAndPurposeCodeOrderByCreatedSequenceDesc(
            String driverRef,
            String hubId,
            String purposeCode);

    Optional<ConsentGrantEntity> findTopByOrderByCreatedSequenceDesc();
}
