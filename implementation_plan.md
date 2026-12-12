# Implementation Plan — Inference Results Write-back Pipeline (Simplified POC)

This plan details the implementation of **Workflow 3 (Upload Prediction)** using the simplified, no-buffering approach (**Option 1**). In this design, prediction records are sent asynchronously in a fire-and-forget manner to keep inference latency low, and network failures are handled on a best-effort basis without local retries or persistence.

---

## Finalized Architecture Choices (Option 1)

1.  **Non-Blocking/Asynchronous Upload**: Inferences will return immediately to the caller. A background task executor will handle the POST request to AI ConneX in a separate thread.
2.  **No Buffering or Retries**: If the network is down or AI ConneX is unreachable, the upload is skipped and the event is logged as a warning. There is no in-memory retry queue or disk persistence.
3.  **UTC Timestamps**: Timestamps are always generated and sent in UTC (`yyyy-MM-dd'T'HH:mm:ss'Z'`).
4.  **No AWS SDK on Edge**: WP500 remains AWS-agnostic. It only POSTs to `/api/v1/inference-results` on AI ConneX.
5.  **Mock S3 & Local Fallback**: Mock AI ConneX will attempt to write JSON payloads to AWS S3. If AWS credentials are missing or the upload fails, it will gracefully fall back to writing files locally in the workspace under `/mock-s3/inference-data/...` to support offline development.

---

## Proposed Changes

```mermaid
sequenceDiagram
    autonumber
    Caller->>InferenceController: POST /api/v1/inference
    InferenceController->>InferenceService: execute JNI inference
    InferenceService-->>InferenceController: prediction outputs (1-4ms)
    InferenceController->>InferenceUploader: uploadResultAsync(payload)
    InferenceController-->>Caller: Return HTTP Response (fast path)
    
    Note over InferenceUploader: Submits to background Executor pool
    InferenceUploader->>Mock AI ConneX: POST /api/v1/inference-results (Timeout: 5s)
    alt Upload fails / timeout
        Mock AI ConneX--xInferenceUploader: Error / Outage
        Note over InferenceUploader: Log warning & drop payload (Option 1)
    else Upload succeeds
        Mock AI ConneX->>InferenceStorageService: Store payload
        alt AWS S3 client ready
            InferenceStorageService->>S3: PutObject to S3
        else Fallback / Offline
            InferenceStorageService->>Local Filesystem: Write to /mock-s3/inference-data/
        end
    end
```

---

### WP500 Edge Runtime

#### [NEW] [InferenceResultRequest.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/port/dto/InferenceResultRequest.java)
Data transfer object matching the write-back contract:
```java
package com.iconnex.edge.application.port.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InferenceResultRequest {
    private String deviceId;
    private String modelId;
    private String modelVersion;
    private String timestamp;
    private Map<String, Float> inputs;
    private Map<String, Float> outputs;
    private long latencyMs;
}
```

#### [MODIFY] [AiConnexClient.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/port/AiConnexClient.java)
Add method signature for result reporting:
```java
void sendInferenceResult(InferenceResultRequest request);
```

#### [MODIFY] [HttpAiConnexClient.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/HttpAiConnexClient.java)
Implement the client POST request to `/api/v1/inference-results`:
```java
@Override
public void sendInferenceResult(InferenceResultRequest request) {
    try {
        restClient.post()
                .uri("/api/v1/inference-results")
                .header("X-Edge-Runtime-Id", request.getDeviceId())
                .header("X-Request-Id", java.util.UUID.randomUUID().toString())
                .body(request)
                .retrieve()
                .toBodilessEntity();
    } catch (Exception e) {
        throw wrapException("/api/v1/inference-results", e);
    }
}
```

#### [NEW] [InferenceUploader.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceUploader.java)
An asynchronous coordinator that dispatches upload requests to a dedicated daemon thread pool:
*   Initializes a `java.util.concurrent.ExecutorService` with a fixed pool size of 2-4 threads using daemon threads.
*   Exposes `public void uploadResultAsync(String modelId, String version, Map<String, ?> inputs, Map<String, Float> outputs, long latencyMs)`.
*   Formats incoming timestamps to UTC string format `yyyy-MM-dd'T'HH:mm:ss'Z'`.
*   Catches upload exceptions and logs them as `WARN` without bubbling or retrying.

#### [MODIFY] [InferenceController.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java)
Inject `InferenceUploader` and submit prediction details asynchronously:
```java
// Inside executeInference
PredictionResult result = inferenceService.performInference(request.getTags());
long latency = result.getInferenceLatencyMs();

// Dispatch write-back asynchronously (non-blocking)
inferenceUploader.uploadResultAsync(
    activePkg.getVersion().getPackageId(),
    version,
    request.getTags(), // Raw PLC tags (inputs)
    result.getPredictions(), // Mapped outputs
    latency
);
```

---

### Mock AI ConneX (Mock Control Plane)

#### [NEW] [InferenceResultController.java](file:///x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/controller/InferenceResultController.java)
Exposes the endpoint `/api/v1/inference-results` to receive and validate edge predictions:
```java
package com.iconnex.mock.controller;

import com.iconnex.mock.service.InferenceStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/inference-results")
@RequiredArgsConstructor
@Slf4j
public class InferenceResultController {

    private final InferenceStorageService storageService;

    @PostMapping
    public ResponseEntity<Map<String, Object>> uploadResult(@RequestBody Map<String, Object> payload) {
        log.info("[MOCK] Received inference result upload from device: {}", payload.get("deviceId"));
        storageService.storeResult(payload);
        return ResponseEntity.ok(Map.of("status", "ACCEPTED"));
    }
}
```

#### [NEW] [InferenceStorageService.java](file:///x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/service/InferenceStorageService.java)
Handles S3 uploads with local disk fallback:
*   Initializes `S3Client` using AWS SDK.
*   Attempts to upload JSON to S3 under `s3://{s3Bucket}/inference-data/{deviceId}/{yyyy-MM-dd}/{timestamp}-{uuid}.json`.
*   If AWS S3 upload fails or credentials are not configured, falls back to writing local files under:
    `{mock.packages.dir}/../mock-s3/inference-data/{deviceId}/{yyyy-MM-dd}/{timestamp}-{uuid}.json` (e.g. `x:/data/runtime/mock-s3/...`).

---

## Verification Plan

### Automated Tests
*   **Unit/Integration Test**: Create `InferenceUploaderTest` in `wp500-edge-runtime` to verify:
    1. `InferenceUploader` correctly submits tasks to the thread pool.
    2. HTTP POST is attempted with exact JSON layout.
    3. Failure logs warning and does not crash the application.
*   Run the Maven test suite:
    ```bash
    mvn clean test
    ```

### Manual Verification
1. Start the Mock Control Plane (`mvn spring-boot:run` on port `8082`).
2. Start the Edge Runtime manually (`mvn spring-boot:run` on port `8081`).
3. Deploy the `motor-power-v1` package from the dashboard.
4. Execute an interactive inference.
5. Verify the logs of both servers:
   * **WP500**: Logs asynchronous dispatch.
   * **Mock AI ConneX**: Logs incoming payload and local/S3 store path.
6. Verify output files exist inside `x:/data/runtime/mock-s3/inference-data/` on fallback.
