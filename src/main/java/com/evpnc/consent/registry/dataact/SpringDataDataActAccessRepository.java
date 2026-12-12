package com.evpnc.consent.registry.dataact;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC CRUD repository for {@code data_act_access_log}. */
public interface SpringDataDataActAccessRepository extends ListCrudRepository<DataActAccessEntity, UUID> {
    List<DataActAccessEntity> findAllByOrderByCreatedSequenceDesc();
}
