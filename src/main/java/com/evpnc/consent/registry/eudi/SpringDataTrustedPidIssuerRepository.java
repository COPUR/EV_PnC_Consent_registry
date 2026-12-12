package com.evpnc.consent.registry.eudi;

import org.springframework.data.repository.ListCrudRepository;

/** Spring Data JDBC repository for {@code trusted_pid_issuers}. */
public interface SpringDataTrustedPidIssuerRepository extends ListCrudRepository<TrustedPidIssuerEntity, String> {
}
