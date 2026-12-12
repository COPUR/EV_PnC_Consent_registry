package com.evpnc.consent.registry.mandate;

import java.util.Optional;
import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@link MandateSpendLedgerEntity}. */
public interface SpringDataMandateSpendLedgerRepository extends ListCrudRepository<MandateSpendLedgerEntity, String> {

    Optional<MandateSpendLedgerEntity> findByLedgerKey(String ledgerKey);
}
