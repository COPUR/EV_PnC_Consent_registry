package com.evpnc.consent.registry.eudi;

/** Pseudonymous result of verifying an EUDI SD-JWT PID presentation + holder kb+jwt (CON-38). */
public record VerifiedPidPresentation(
        String issuerId, String assuranceLevel, EudiLegalBasis legalBasis,
        String credentialHash, String holderJwkThumbprint) {
}
