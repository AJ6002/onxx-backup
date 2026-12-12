package com.iconnex.mock.controller;

import com.iconnex.mock.service.InferenceStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Controller exposing REST endpoints to receive edge runtime inference results.
 */
@RestController
@RequestMapping("/api/v1/inference-results")
@RequiredArgsConstructor
@Slf4j
@CrossOrigin
public class InferenceResultController {

    private final InferenceStorageService storageService;

    /**
     * Receives prediction write-back details from an edge node.
     *
     * <p>Endpoint: {@code POST /api/v1/inference-results}</p>
     *
     * @param payload Map of inference results containing deviceId, modelId, inputs, outputs, etc.
     * @return Status response indicating the payload was accepted.
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> uploadResult(@RequestBody Map<String, Object> payload) {
        String deviceId = (String) payload.get("deviceId");
        String modelId = (String) payload.get("modelId");
        log.info("[MOCK] Received inference result from device: {} for model: {}", deviceId, modelId);
        log.debug("[MOCK] Inference payload: {}", payload);

        // Process storage asynchronously or synchronously (synchronous is fine for mock)
        storageService.storeResult(payload);

        return ResponseEntity.ok(Map.of(
                "status", "ACCEPTED",
                "deviceId", deviceId != null ? deviceId : "unknown"
        ));
    }
}
