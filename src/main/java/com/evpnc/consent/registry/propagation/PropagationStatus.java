package com.evpnc.consent.registry.propagation;

/**
 * Delivery lifecycle status for a hub revocation propagation task (RC-REV-002).
 */
public enum PropagationStatus {
    PENDING,
    DELIVERED,
    FAILED_RETRYABLE,
    ESCALATED,
    DEAD_LETTER
}
