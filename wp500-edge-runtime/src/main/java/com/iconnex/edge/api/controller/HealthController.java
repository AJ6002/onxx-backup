package com.iconnex.edge.api.controller;

import com.iconnex.edge.api.response.HealthResponse;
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
@RequestMapping("/api/v1/health")
@RequiredArgsConstructor
public class HealthController {

    private final ActiveModelManager activeModelManager;
    private final MetricsTracker metricsTracker;

    @GetMapping
    public ResponseEntity<HealthResponse> getHealth() {
        metricsTracker.incrementHealth();
        EdgePackage activePkg = activeModelManager.getActivePackage();
        RuntimeState state = activeModelManager.getRuntimeState();


        String activeModelId = activePkg != null ? activePkg.getVersion().getPackageId() : "none";
        boolean modelLoaded = (state == RuntimeState.ACTIVE || state == RuntimeState.ROLLBACK_ACTIVE);

        HealthResponse response = HealthResponse.builder()
                .status("UP")
                .version("1.0.0")
                .activeModel(activeModelId)
                .modelLoaded(modelLoaded)
                .runtimeState(state)
                .build();
        return ResponseEntity.ok(response);
    }
}
