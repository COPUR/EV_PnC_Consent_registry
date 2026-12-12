package com.evpnc.consent.registry.guest;

import com.evpnc.consent.registry.guest.GuestAfirModels.AdHocChannelResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestPreauthResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.GuestQuoteResponse;
import com.evpnc.consent.registry.guest.GuestAfirModels.IdempotentGuestRecord;
import com.evpnc.consent.registry.tenancy.TenantId;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Persistence port for tenant-isolated AFIR guest ad-hoc channels, quotes, and preauths. */
public interface GuestAfirRepositoryPort {

    <T> T inGuestLock(TenantId tenantId, Supplier<T> action);

    Optional<AdHocChannelResponse> findChannel(TenantId tenantId, String evseUid);

    void saveChannel(TenantId tenantId, AdHocChannelResponse channel);

    Optional<GuestQuoteResponse> findQuote(TenantId tenantId, UUID quoteId);

    void saveQuote(TenantId tenantId, GuestQuoteResponse quote);

    Optional<GuestPreauthResponse> findPreauth(TenantId tenantId, UUID preauthId);

    void savePreauth(TenantId tenantId, GuestPreauthResponse preauth);

    <T> Optional<IdempotentGuestRecord<T>> findIdempotency(
            TenantId tenantId, String scopeKey, String idempotencyKey, Class<T> responseType);

    void saveIdempotency(
            TenantId tenantId, String scopeKey, String idempotencyKey, String fingerprint, Object response);
}
