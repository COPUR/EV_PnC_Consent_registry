package com.evpnc.consent.registry.eudi;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

/** Spring Data JDBC row for {@code eudi_pid_bindings}. */
@Table("eudi_pid_bindings")
public record EudiPidBindingEntity(
        @Id @Column("binding_id") UUID bindingId,
        @Column("driver_ref") String driverRef,
        @Column("emaid") String emaid,
        @Column("pid_issuer_id") String pidIssuerId,
        @Column("pid_credential_hash") String pidCredentialHash,
        @Column("holder_jwk_thumbprint") String holderJwkThumbprint,
        @Column("assurance_level") String assuranceLevel,
        @Column("legal_basis") String legalBasis,
        @Column("status") String status,
        @Column("rejection_reason_code") String rejectionReasonCode,
        @Column("mandate_id") UUID mandateId,
        @Column("revoked_at") OffsetDateTime revokedAt,
        @Column("revocation_reason") String revocationReason,
        @Column("created_at") OffsetDateTime createdAt,
        @Column("updated_at") OffsetDateTime updatedAt,
        @Column("created_sequence") long createdSequence) {
}
