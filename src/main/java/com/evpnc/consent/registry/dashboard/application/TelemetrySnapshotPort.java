package com.evpnc.consent.registry.dashboard.application;

import com.evpnc.consent.registry.dashboard.application.DashboardModels.TelemetrySnapshot;

/**
 * Port providing rolling HTTP operational latency and availability telemetry.
 */
public interface TelemetrySnapshotPort {

    TelemetrySnapshot snapshot();
}
