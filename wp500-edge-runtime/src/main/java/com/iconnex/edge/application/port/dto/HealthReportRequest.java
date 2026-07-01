package com.iconnex.edge.application.port.dto;

import lombok.Builder;
import lombok.Data;

/**
 * Health heartbeat payload sent to AI ConneX on a recurring schedule.
 *
 * <p>Schema is frozen per Recommendation #13 to prevent independent drift
 * between the WP500 runtime and the control plane.
 *
 * <h3>Schema version: v1</h3>
 */
@Data
@Builder
public class HealthReportRequest {

    private String schemaVersion;     // always "v1"
    private String requestId;         // unique per-request UUID (Recommendation #15)
    private String edgeRuntimeId;     // runtime identity (Recommendation #15)

    private String timestamp;         // ISO-8601 time of collection

    private String runtimeState;      // current RuntimeState enum name
    private String activePackageId;   // packageId of the currently active model, or null

    // — JVM metrics
    private JvmMetrics jvm;

    // — OS metrics
    private OsMetrics os;

    // — Inference metrics
    private InferenceMetrics inference;

    @Data
    @Builder
    public static class JvmMetrics {
        private long heapUsedMb;
        private long heapMaxMb;
        private long gcCount;
    }

    @Data
    @Builder
    public static class OsMetrics {
        private double loadAvg;
        private double cpuUsagePercent;
    }

    @Data
    @Builder
    public static class InferenceMetrics {
        private long   totalInferences;
        private double successRate;      // 0.0–1.0
        private double avgLatencyMs;
    }
}
