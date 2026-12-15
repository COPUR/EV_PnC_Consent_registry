package com.evpnc.consent.registry.grants;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link ConsentGrantEntity}.
 */
public interface SpringDataGrantRepository extends ListCrudRepository<ConsentGrantEntity, UUID> {

    List<ConsentGrantEntity> findTop500ByOrderByCreatedSequenceDesc();

    Slice<ConsentGrantEntity> findByDriverRefOrderByCreatedSequenceDesc(String driverRef, Pageable pageable);

    List<ConsentGrantEntity> findByDriverRefAndStatusOrderByCreatedSequenceDesc(
            String driverRef, String status, Pageable pageable);

    List<ConsentGrantEntity> findTop100ByDriverRefAndHubIdOrderByCreatedSequenceDesc(String driverRef, String hubId);

    List<ConsentGrantEntity> findTop100ByDriverRefAndHubIdAndPurposeCodeOrderByCreatedSequenceDesc(
            String driverRef, String hubId, String purposeCode);
}
