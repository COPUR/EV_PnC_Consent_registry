package com.evpnc.consent.registry.grants;

import com.evpnc.consent.registry.safeguards.SafeguardRecord;

/**
 * Publishes consent grant and safeguard state changes to the Decision PDP read model.
 */
public interface DecisionProjectionPublisher {

    DecisionProjectionPublisher NO_OP = new DecisionProjectionPublisher() { };

    default void publishGrantActive(ConsentGrant grant, SafeguardRecord safeguard) {
    }

    default void publishGrantRevoked(ConsentGrant grant) {
    }
}
