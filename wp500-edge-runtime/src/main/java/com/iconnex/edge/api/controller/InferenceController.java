package com.iconnex.edge.api.controller;

import com.iconnex.edge.api.request.PredictionRequest;
import com.iconnex.edge.api.response.PredictionResponse;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.InferenceService;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.PredictionResult;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.iconnex.edge.application.MetricsTracker;
import java.io.IOException;

@RestController
@RequestMapping("/api/v1/inference")
@RequiredArgsConstructor
public class InferenceController {

    private final InferenceService inferenceService;
    private final ActiveModelManager activeModelManager;
    private final MetricsTracker metricsTracker;

    @PostMapping
    public ResponseEntity<PredictionResponse> executeInference(@Valid @RequestBody PredictionRequest request) throws IOException {
        if (activeModelManager.getRuntimeState() != com.iconnex.edge.domain.RuntimeState.ACTIVE) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE).build();
        }

        long startTime = System.currentTimeMillis();
        try {
            PredictionResult result = inferenceService.performInference(request.getModelId(), request.getTags());
            long latency = result.getInferenceLatencyMs();
            metricsTracker.incrementInference(true, latency);
            metricsTracker.addEvent("Inference executed successfully. Latency: " + latency + "ms");
            
            EdgePackage activePkg = activeModelManager.getActivePackage();
            String version = activePkg != null ? activePkg.getVersion().getPackageVersion() : "unknown";

            PredictionResponse response = PredictionResponse.builder()
                    .outputs(result.getPredictions())
                    .latencyMs(latency)
                    .modelVersion(version)
                    .build();

            return ResponseEntity.ok(response);
        } catch (Exception e) {
            metricsTracker.incrementInference(false, System.currentTimeMillis() - startTime);
            metricsTracker.addEvent("Inference execution failed: " + e.getMessage());
            throw e;
        }
    }
}
