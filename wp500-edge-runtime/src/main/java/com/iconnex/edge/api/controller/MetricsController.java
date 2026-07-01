package com.iconnex.edge.api.controller;

import com.iconnex.edge.api.response.MetricsResponse;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.MetricsTracker;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.RuntimeState;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/metrics")
@RequiredArgsConstructor
public class MetricsController {

    private final MetricsTracker metricsTracker;
    private final ActiveModelManager activeModelManager;

    @GetMapping
    public ResponseEntity<MetricsResponse> getMetrics() {
        EdgePackage activePkg = activeModelManager.getActivePackage();
        RuntimeState state = activeModelManager.getRuntimeState();
        
        String activeModelId = activePkg != null ? activePkg.getVersion().getPackageId() : "none";
        boolean modelLoaded = (state == RuntimeState.ACTIVE || state == RuntimeState.ROLLBACK_ACTIVE);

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
                .build();

        return ResponseEntity.ok(response);
    }
}
