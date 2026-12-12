package com.iconnex.edge.application;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.dto.InferenceResultRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
public class InferenceUploader {

    private final AiConnexClient aiConnexClient;
    private final RuntimeRegistrationService registrationService;
    private final ExecutorService executorService;

    public InferenceUploader(AiConnexClient aiConnexClient, RuntimeRegistrationService registrationService) {
        this.aiConnexClient = aiConnexClient;
        this.registrationService = registrationService;
        
        // Asynchronous fire-and-forget background upload using daemon threads
        this.executorService = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "inference-uploader-worker");
            thread.setDaemon(true);
            return thread;
        });
        log.info("[UPLOADER] Initialized InferenceUploader with background thread pool.");
    }

    public void uploadResultAsync(String modelId, String version, Map<String, ?> rawInputs, Map<String, Float> mappedOutputs, long latencyMs) {
        String edgeRuntimeId = registrationService.getEdgeRuntimeId();
        
        // Format inputs safely to floats
        Map<String, Float> inputs = new HashMap<>();
        if (rawInputs != null) {
            for (Map.Entry<String, ?> entry : rawInputs.entrySet()) {
                Object val = entry.getValue();
                if (val instanceof Number) {
                    inputs.put(entry.getKey(), ((Number) val).floatValue());
                } else if (val != null) {
                    try {
                        inputs.put(entry.getKey(), Float.parseFloat(val.toString().trim()));
                    } catch (NumberFormatException e) {
                        log.debug("[UPLOADER] Could not convert raw input tag {}={} to float, skipping.", entry.getKey(), val);
                    }
                }
            }
        }

        // Build the request payload (Option 1 - No Buffer, UTC timestamp)
        InferenceResultRequest request = InferenceResultRequest.builder()
                .deviceId(edgeRuntimeId)
                .modelId(modelId)
                .version(version)
                .timestamp(Instant.now().toString()) // Instant.toString() is always in UTC format (e.g. 2026-07-02T18:30:00Z)
                .inputs(inputs)
                .prediction(mappedOutputs)
                .latencyMs(latencyMs)
                .build();

        // Submit task to background thread pool
        executorService.submit(() -> {
            try {
                aiConnexClient.sendInferenceResult(request);
                log.debug("[UPLOADER] Inference result uploaded successfully for model: {}", modelId);
            } catch (Exception e) {
                // Best effort - log warning and drop payload (Option 1)
                log.warn("[UPLOADER] Best effort upload failed for model: {}. Reason: {}", modelId, e.getMessage());
            }
        });
    }

    @PreDestroy
    public void shutdown() {
        log.info("[UPLOADER] Shutting down InferenceUploader executor service.");
        executorService.shutdown();
        try {
            if (!executorService.awaitTermination(2, TimeUnit.SECONDS)) {
                executorService.shutdownNow();
            }
        } catch (InterruptedException e) {
            executorService.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
