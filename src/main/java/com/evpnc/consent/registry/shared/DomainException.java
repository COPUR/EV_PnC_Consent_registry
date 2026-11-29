package com.evpnc.consent.registry.shared;

import java.util.Objects;

/**
 * Base domain exception carrying a stable machine-readable error code and semantic category.
 */
public class DomainException extends RuntimeException {

    private final ErrorKind errorKind;
    private final String errorCode;

    public DomainException(ErrorKind errorKind, String errorCode, String message) {
        super(Objects.requireNonNull(message, "message must not be null"));
        this.errorKind = Objects.requireNonNull(errorKind, "errorKind must not be null");
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
    }

    public ErrorKind getErrorKind() {
        return errorKind;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
