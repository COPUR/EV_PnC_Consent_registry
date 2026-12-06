package com.evpnc.consent.registry.outbox;

/**
 * Operational lifecycle state of the background outbox relay worker.
 */
public enum OutboxRelayState {
    RUNNING,
    PAUSED,
    RESTARTING,
    STOPPED
}
