package com.evpnc.consent.registry.dataact;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC CRUD repository for {@code data_act_shares}. */
public interface SpringDataDataActShareRepository extends ListCrudRepository<DataActShareEntity, UUID> {
    List<DataActShareEntity> findByDriverRefOrderByCreatedSequenceDesc(String driverRef, Pageable pageable);

    List<DataActShareEntity> findAllByOrderByCreatedSequenceDesc(Pageable pageable);
}
