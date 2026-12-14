package com.evpnc.consent.registry.grants;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/**
 * Spring Data JDBC repository for {@link ConsentGrantEntity}.
 */
public interface SpringDataGrantRepository extends ListCrudRepository<ConsentGrantEntity, UUID> {

    List<ConsentGrantEntity> findTop500ByOrderByCreatedSequenceDesc();

    List<ConsentGrantEntity> findTop100ByDriverRefAndHubIdOrderByCreatedSequenceDesc(String driverRef, String hubId);

    List<ConsentGrantEntity> findTop100ByDriverRefAndHubIdAndPurposeCodeOrderByCreatedSequenceDesc(
            String driverRef, String hubId, String purposeCode);
}
