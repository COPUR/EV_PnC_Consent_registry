package com.evpnc.consent.registry.propagation;

/**
 * Strategy port for delivering a revocation propagation task to a downstream roaming hub.
 */
@FunctionalInterface
public interface PropagationDispatcher {

    DispatchResult dispatch(PropagationTask task);

    record DispatchResult(boolean delivered, String ackReference, String errorDetail) {

        public static DispatchResult success(String ackReference) {
            return new DispatchResult(true, ackReference, null);
        }

        public static DispatchResult failure(String errorDetail) {
            return new DispatchResult(false, null, errorDetail);
        }
    }
}
