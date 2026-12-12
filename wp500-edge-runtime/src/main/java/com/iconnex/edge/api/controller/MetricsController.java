package com.iconnex.edge.api.controller;

import com.iconnex.edge.api.response.MetricsResponse;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.MetricsTracker;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.RuntimeState;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/metrics")
@RequiredArgsConstructor
@CrossOrigin
public class MetricsController {

    private final MetricsTracker metricsTracker;
    private final ActiveModelManager activeModelManager;
    private final com.iconnex.edge.infrastructure.InferenceEngine inferenceEngine;

    @GetMapping
    public ResponseEntity<MetricsResponse> getMetrics() {
        EdgePackage activePkg = activeModelManager.getActivePackage();
        RuntimeState state = activeModelManager.getRuntimeState();
        
        String activeModelId = activePkg != null ? activePkg.getVersion().getPackageId() : "none";
        boolean modelLoaded = (state == RuntimeState.ACTIVE || state == RuntimeState.ROLLBACK_ACTIVE);

        long freePhysical = -1;
        long totalPhysical = -1;
        java.lang.management.OperatingSystemMXBean osBean = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            freePhysical = sunOs.getFreePhysicalMemorySize() / (1024 * 1024);
            totalPhysical = sunOs.getTotalPhysicalMemorySize() / (1024 * 1024);
        }

        long freeJvm = Runtime.getRuntime().freeMemory() / (1024 * 1024);
        long totalJvm = Runtime.getRuntime().totalMemory() / (1024 * 1024);
        long maxJvm = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        boolean jniSessionActive = inferenceEngine.isLoaded();

        MetricsResponse response = MetricsResponse.builder()
                .activeModelId(activeModelId)
                .runtimeState(state)
                .modelLoaded(modelLoaded)
                .inferenceHits(metricsTracker.getInferenceHits())
                .inferenceSuccess(metricsTracker.getInferenceSuccess())
                .inferenceFailed(metricsTracker.getInferenceFailed())
                .avgInferenceLatencyMs(metricsTracker.getAvgInferenceLatencyMs())
                .installHits(metricsTracker.getInstallHits())
                .installSuccess(metricsTracker.getInstallSuccess())
                .installFailed(metricsTracker.getInstallFailed())
                .healthHits(metricsTracker.getHealthHits())
                .recentEvents(metricsTracker.getRecentEvents())
                .freePhysicalMemoryMb(freePhysical)
                .totalPhysicalMemoryMb(totalPhysical)
                .freeJvmMemoryMb(freeJvm)
                .totalJvmMemoryMb(totalJvm)
                .maxJvmMemoryMb(maxJvm)
                .jniSessionActive(jniSessionActive)
                .build();

        return ResponseEntity.ok(response);
    }
}
