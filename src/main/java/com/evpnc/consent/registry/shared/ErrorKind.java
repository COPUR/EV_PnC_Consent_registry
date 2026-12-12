package com.evpnc.consent.registry.shared;

/**
 * Transport-agnostic error categories mapped at the web boundary to HTTP status codes.
 */
public enum ErrorKind {
    BAD_REQUEST,
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    CONFLICT,
    INTERNAL
}
