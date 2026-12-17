package com.evpnc.consent.registry.eudi;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@code eudi_pid_bindings}. */
public interface SpringDataEudiPidBindingRepository extends ListCrudRepository<EudiPidBindingEntity, UUID> {
    List<EudiPidBindingEntity> findByDriverRefOrderByCreatedSequenceDesc(String driverRef, Pageable pageable);

    List<EudiPidBindingEntity> findAllByOrderByCreatedSequenceDesc(Pageable pageable);
}
