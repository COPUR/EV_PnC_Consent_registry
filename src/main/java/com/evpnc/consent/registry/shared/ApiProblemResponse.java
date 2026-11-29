package com.evpnc.consent.registry.shared;

import java.time.Instant;
import java.util.List;

/**
 * Structured RFC 9457 error response returned at the HTTP boundary.
 */
public record ApiProblemResponse(
        String type,
        String title,
        int status,
        String code,
        String detail,
        String instance,
        String correlationId,
        Instant timestamp,
        List<FieldValidationDetail> errors) {

    public ApiProblemResponse {
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public record FieldValidationDetail(
            String field,
            String code,
            String message) {
    }
}
