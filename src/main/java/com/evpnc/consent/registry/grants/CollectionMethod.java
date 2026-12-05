package com.evpnc.consent.registry.grants;

/**
 * Mechanism used to collect explicit data-subject consent.
 */
public enum CollectionMethod {
    EXPLICIT_OPT_IN,
    IN_APP_EXPLICIT,
    LAYERED_CONSENT_SCREEN,
    EDEVLET_CONSENT_BRIDGE,
    DPO_ASSISTED
}
