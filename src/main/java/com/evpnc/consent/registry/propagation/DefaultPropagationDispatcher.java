package com.evpnc.consent.registry.propagation;

import org.springframework.stereotype.Component;

/**
 * Default in-process {@link PropagationDispatcher} acknowledging local hub dispatch simulation.
 */
@Component
public class DefaultPropagationDispatcher implements PropagationDispatcher {

    @Override
    public DispatchResult dispatch(PropagationTask task) {
        return DispatchResult.success("hub-ack:" + task.hubId() + ":" + task.taskId());
    }
}
