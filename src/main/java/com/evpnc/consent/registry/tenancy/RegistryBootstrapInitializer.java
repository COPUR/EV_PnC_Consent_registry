package com.evpnc.consent.registry.tenancy;

import com.evpnc.consent.registry.catalogue.CatalogueService;
import com.evpnc.consent.registry.safeguards.SafeguardMechanism;
import com.evpnc.consent.registry.safeguards.SafeguardService;
import com.evpnc.consent.registry.safeguards.SafeguardStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Env-gated bootstrap seeder for a single configured tenant's EV-J1/EV-J2 purpose and partner safeguards.
 */
@Component
public class RegistryBootstrapInitializer implements ApplicationRunner {

    private final CatalogueService catalogueService;
    private final SafeguardService safeguardService;
    private final Clock clock;
    private final String bootstrapTenantId;

    public RegistryBootstrapInitializer(
            CatalogueService catalogueService,
            SafeguardService safeguardService,
            Clock clock,
            @Value("${registry.bootstrap.tenant-id:}") String bootstrapTenantId) {
        this.catalogueService = Objects.requireNonNull(catalogueService, "catalogueService must not be null");
        this.safeguardService = Objects.requireNonNull(safeguardService, "safeguardService must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.bootstrapTenantId = bootstrapTenantId == null ? "" : bootstrapTenantId.trim();
    }

    @Override
    public void run(ApplicationArguments args) {
        if (bootstrapTenantId.isBlank()) {
            return;
        }
        TenantId tenantId = TenantId.of(bootstrapTenantId);
        Instant now = clock.instant();
        catalogueService.registerPurpose(
                tenantId,
                "CHARGING-AUTHORISATION",
                "Plug & Charge Authorisation",
                "EV Plug and Charge consent",
                Set.of("EMAID", "SESSION_CDR", "EMAID_CONTRACT_REF", "TOKEN_UID"),
                "EXPLICIT_CONSENT",
                "v1",
                "sha256-evj1",
                true);
        safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                tenantId,
                "hubject",
                "DE",
                SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                "KVKK-SCC-2026-EVJ1",
                SafeguardStatus.ACTIVE,
                now.minusSeconds(60),
                now.minusSeconds(60),
                now.minusSeconds(60),
                now.plusSeconds(31536000L)));
        safeguardService.registerSafeguard(new SafeguardService.RegisterSafeguardCommand(
                tenantId,
                "gireve",
                "FR",
                SafeguardMechanism.KVKK_STANDARD_CONTRACT,
                "KVKK-SCC-2026-EVJ2-GIREVE",
                SafeguardStatus.ACTIVE,
                now.minusSeconds(60),
                now.minusSeconds(60),
                now.minusSeconds(60),
                now.plusSeconds(31536000L)));
    }
}
