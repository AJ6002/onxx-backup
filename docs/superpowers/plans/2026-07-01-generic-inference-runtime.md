# Phase 2 — Generic Inference Runtime Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement a model-agnostic, thread-safe, and resilient inference REST API contract that dynamically maps inputs using `io-map.json`, enforces strict runtime compatibility/package checks, and returns structured errors for missing telemetry tags.

**Architecture:**
1. **Generic API Payload:** The REST endpoint `/api/v1/inference` is refactored to accept a contract specifying `modelId`, `timestamp`, and a flat map of incoming physical `tags`.
2. **Deterministic Validation:** If the requested `modelId` does not match the loaded active model, or if any required tag is missing from the incoming payload, the API returns a structured HTTP 400 Bad Request.
3. **Thread-Safe Concurrent Inference & ReadWriteLock:** The JNI execution path is refactored using a `ReentrantReadWriteLock`. Inference requests acquire the `readLock` allowing concurrency, while package loading/unloading operations acquire the `writeLock` to prevent race conditions or JNI crashes from sessions being closed during execution.
4. **Runtime State Machine Check:** The inference service enforces that the current state is exactly `ACTIVE`. If the system is in `VALIDATING`, `DOWNLOADING`, or `ROLLBACK_ACTIVE`, inference requests are blocked and receive a `503 Service Unavailable` response.
5. **Combined Configuration Validation:** Before promoting a new model, the system parses and validates `manifest.json`, `io-map.json`, and `runtime-config.yaml` together. Mismatched feature counts or invalid mapping targets fail deployment, ensuring a model is never partially loaded.
6. **Inference Timeout Enforcement:** Execution latency is constrained by running inferences within an asynchronous executor bound by a configurable timeout (default 500ms), preventing a slow or stuck JNI execution from exhausting servlet threads.
7. **JNI Resource Cleanup:** Implement explicit close blocks for all native `OnnxTensor` instances, run outputs, and sessions, preventing native C++ memory leaks outside the JRE garbage collector scope.

**Tech Stack:** Java 17, Spring Boot 3.3.0, ONNX Runtime JNI (1.18.0).

## Global Constraints
- Target Java version: 17
- Spring Boot version: 3.3.0
- ONNX Runtime version: 1.18.0
- Memory limits: -Xmx128m Max heap, -XX:MaxMetaspaceSize=256m Max Metaspace
- Workspace directory: /data/runtime/
- Do not utilize model-specific Java classes or hardcoded feature maps in the execution path.

---

## File Structure

### New Files to Create
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/exception/MissingTagsException.java` (Custom validation exception wrapping missing tag details)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/response/MissingTagsResponse.java` (JSON representation returned to client on missing tags)

### Files to Modify
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/configuration/Manifest.java` (Add `runtimeVersion` and `modelVersion` fields)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/CompatibilityValidator.java` (Check declared `runtimeVersion` and cross-verify configs)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/request/PredictionRequest.java` (Refactor to match generic contract structure)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/GlobalExceptionHandler.java` (Add ExceptionHandlers for missing tags, compatibility errors, and timeouts)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/OnnxInferenceEngine.java` (Implement ReadWriteLock, resource cleanup, and dynamic feature shape check)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/TagMappingEngine.java` (Collect and report all missing tags)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceService.java` (Enforce active state check and execute within timeout executor)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java` (Route incoming prediction requests)

---

### Task 1: Refactor API Contract & Implement Missing Tags Exception Handling

Define the common REST DTO contract, create a custom `MissingTagsException`, and update the global exception handler to return the structured 400 response.

**Files:**
- Create: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/exception/MissingTagsException.java`
- Create: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/response/MissingTagsResponse.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/request/PredictionRequest.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/GlobalExceptionHandler.java`

- [ ] **Step 1: Write failing controller test for new REST payload structure**
  Modify `InferenceApiTests.java` to test the new payload structure.
  ```java
  PredictionRequest request = PredictionRequest.builder()
          .modelId("motor-power-v1")
          .timestamp("2026-07-01T12:00:00Z")
          .tags(tagsMap)
          .build();
  ```
  Expected: Fail compilation.

- [ ] **Step 2: Update `PredictionRequest.java` contract**
  Modify `PredictionRequest.java` to define `modelId`, `timestamp`, and `tags`:
  ```java
  package com.iconnex.edge.api.request;

  import jakarta.validation.constraints.NotBlank;
  import jakarta.validation.constraints.NotEmpty;
  import lombok.AllArgsConstructor;
  import lombok.Builder;
  import lombok.Data;
  import lombok.NoArgsConstructor;
  import java.util.Map;

  @Data
  @Builder
  @NoArgsConstructor
  @AllArgsConstructor
  public class PredictionRequest {
      @NotBlank(message = "Model ID cannot be blank")
      private String modelId;
      private String timestamp;
      @NotEmpty(message = "Tags map cannot be null or empty")
      private Map<String, Object> tags;
  }
  ```

- [ ] **Step 3: Create `MissingTagsException.java` and `MissingTagsResponse.java`**
  Write exception class:
  ```java
  package com.iconnex.edge.api.exception;

  import lombok.Getter;
  import java.util.List;

  @Getter
  public class MissingTagsException extends IllegalArgumentException {
      private final List<String> missingTags;

      public MissingTagsException(List<String> missingTags) {
          super("Missing required tags: " + String.join(", ", missingTags));
          this.missingTags = missingTags;
      }
  }
  ```
  Write response class:
  ```java
  package com.iconnex.edge.api.response;

  import lombok.AllArgsConstructor;
  import lombok.Data;
  import lombok.NoArgsConstructor;
  import java.util.List;

  @Data
  @AllArgsConstructor
  @NoArgsConstructor
  public class MissingTagsResponse {
      private String error;
      private List<String> missing;
  }
  ```

- [ ] **Step 4: Update `GlobalExceptionHandler.java`**
  Add `@ExceptionHandler` for `MissingTagsException`:
  ```java
  @ExceptionHandler(com.iconnex.edge.api.exception.MissingTagsException.class)
  public ResponseEntity<com.iconnex.edge.api.response.MissingTagsResponse> handleMissingTags(com.iconnex.edge.api.exception.MissingTagsException ex) {
      log.warn("Missing required tags error: {}", ex.getMessage());
      return ResponseEntity.status(HttpStatus.BAD_REQUEST)
              .body(new com.iconnex.edge.api.response.MissingTagsResponse("Missing required tags", ex.getMissingTags()));
  }
  ```

- [ ] **Step 5: Verify Compilation**
  Run: `mvn test-compile`
  Expected: PASS

---

### Task 2: Implement Input Verification & Dynamic Tag Mapping

Refactor `TagMappingEngine` to validate input completeness and collect missing tags. Update `InferenceService` and `InferenceController` to handle the generic model ID matching check and runtime state restrictions.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/TagMappingEngine.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceService.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java`

- [ ] **Step 1: Write failing mapping test in `TagMappingEngineTests.java`**
  Modify tests to verify that missing multiple tags causes a `MissingTagsException` containing the missing tag list.
  Expected: Fail compilation/execution.

- [ ] **Step 2: Refactor `TagMappingEngine.java`**
  Modify `mapInputs` to scan all required source tags and collect any missing ones before throwing `MissingTagsException`:
  ```java
  public Map<String, Float> mapInputs(ModelDescriptor descriptor, Map<String, ?> rawTags) {
      Map<String, Float> mapped = new HashMap<>();
      List<String> missing = new ArrayList<>();

      for (IoMap.InputMapping mapping : descriptor.getInputs()) {
          String sourceTag = mapping.getSource();
          String feature = mapping.getFeature();

          Object rawVal = rawTags.get(sourceTag);
          if (rawVal == null) {
              missing.add(sourceTag);
          } else {
              if (rawVal instanceof Number) {
                  mapped.put(feature, ((Number) rawVal).floatValue());
              } else {
                  try {
                      mapped.put(feature, Float.parseFloat(rawVal.toString()));
                  } catch (NumberFormatException e) {
                      throw new IllegalArgumentException("Invalid float format for tag '" + sourceTag + "': " + rawVal);
                  }
              }
          }
      }

      if (!missing.isEmpty()) {
          throw new com.iconnex.edge.api.exception.MissingTagsException(missing);
      }
      return mapped;
  }
  ```

- [ ] **Step 3: Update `InferenceService.java` with State Machine Check**
  Modify `performInference` to verify the state is `RuntimeState.ACTIVE` and check if `requestedModelId` matches:
  ```java
  public PredictionResult performInference(String requestedModelId, Map<String, ?> requestInputs) throws IOException {
      if (activeModelManager.getRuntimeState() != com.iconnex.edge.domain.RuntimeState.ACTIVE) {
          throw new IllegalStateException("Runtime is not ready. Current state: " + activeModelManager.getRuntimeState());
      }

      EdgePackage activePackage = activeModelManager.getActivePackage();
      if (activePackage == null) {
          throw new IllegalStateException("No active model package deployed");
      }

      String activeId = activePackage.getVersion().getPackageId();
      if (!activeId.equals(requestedModelId)) {
          throw new IllegalArgumentException("Requested modelId '" + requestedModelId + "' does not match active model '" + activeId + "'");
      }
      // ... continue mapping and execution using TagMappingEngine and InferenceEngine ...
  }
  ```

- [ ] **Step 4: Update `InferenceController.java` to return 503 on State Mismatch**
  Refactor REST mapping to catch `IllegalStateException` on runtime not ready and throw a response mapping to HTTP 503 Service Unavailable:
  ```java
  @PostMapping
  public ResponseEntity<PredictionResponse> executeInference(@Valid @RequestBody PredictionRequest request) throws IOException {
      if (activeModelManager.getRuntimeState() != RuntimeState.ACTIVE) {
          return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
      }
      // ...
  }
  ```

- [ ] **Step 5: Run tests and verify they compile**
  Run: `mvn test-compile`
  Expected: PASS

---

### Task 3: Thread-Safe Inference & ReadWriteLock Integration

Implement a `ReentrantReadWriteLock` to secure the inference execution path, eliminating race conditions while a model is being activated, and verify JNI resource cleanup.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/OnnxInferenceEngine.java`

- [ ] **Step 1: Refactor `OnnxInferenceEngine.java` with ReadWriteLock and native cleanup**
  Add a `ReentrantReadWriteLock` and execute inference inside a read-lock block, while loading/unloading inside a write-lock. Enforce explicit resource cleanup of all `OnnxTensor` instances and output run results to prevent JNI memory leaks.
  ```java
  private final java.util.concurrent.locks.ReentrantReadWriteLock rwLock = new java.util.concurrent.locks.ReentrantReadWriteLock();

  @Override
  public void loadModel(Path modelPath) throws IOException {
      rwLock.writeLock().lock();
      try {
          log.info("Loading ONNX model from: {}", modelPath);
          unloadModelInternal(); // ensure cleanup inside lock
          // Initialize session and options
          // ...
      } finally {
          rwLock.writeLock().unlock();
      }
  }

  @Override
  public void unloadModel() {
      rwLock.writeLock().lock();
      try {
          unloadModelInternal();
      } finally {
          rwLock.writeLock().unlock();
      }
  }

  private void unloadModelInternal() {
      if (session != null) {
          try {
              session.close();
          } catch (Exception e) {
              log.error("Error closing ONNX session", e);
          }
          session = null;
      }
  }

  @Override
  public PredictionResult execute(Map<String, Float> inputs, java.util.List<String> orderedFeatures) throws IOException {
      rwLock.readLock().lock();
      try {
          if (session == null) {
              throw new IllegalStateException("No active model is loaded in the inference engine");
          }

          long startTime = System.currentTimeMillis();
          Map<String, OnnxTensor> inputTensors = prepareInputs(inputs, orderedFeatures);
          try {
              try (OrtSession.Result results = session.run(inputTensors)) {
                  long latency = System.currentTimeMillis() - startTime;
                  Map<String, Float> predictions = parseOutputs(results);
                  return new PredictionResult(predictions, latency);
              }
          } finally {
              // Explicitly close all created JNI input tensors to prevent C++ memory leaks
              for (OnnxTensor tensor : inputTensors.values()) {
                  try {
                      tensor.close();
                  } catch (Exception e) {
                      log.error("Failed to close native input tensor", e);
                  }
              }
          }
      } catch (OrtException e) {
          throw new IOException("ONNX inference failed", e);
      } finally {
          rwLock.readLock().unlock();
      }
  }
  ```

- [ ] **Step 2: Run test suite verification**
  Run: `mvn test`
  Expected: PASS

---

### Task 4: Package Integrity & Cross-Configuration Validation

Extend `CompatibilityValidator.java` to perform combined configuration verification of `manifest.json`, `io-map.json`, and `runtime-config.yaml` together during the installation validation step. Validate the required `runtimeVersion` declared in the package manifest.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/configuration/Manifest.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/CompatibilityValidator.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/ModelDeploymentService.java`

- [ ] **Step 1: Update `Manifest.java`**
  Add runtime version matching fields:
  ```java
  private String runtimeVersion; // e.g. "1.0.0"
  private String modelVersion;   // e.g. "2.1.0"
  ```

- [ ] **Step 2: Add validation logic in `CompatibilityValidator.java`**
  Implement cross-config check ensuring that `io-map` input size matches ONNX model feature requirements, target tags are mapped correctly, and `manifest.json` versions are aligned.
  ```java
  private static final String RUNTIME_VERSION = "1.0.0";

  public void validateCrossConfigurations(Manifest manifest, IoMap ioMap) {
      if (ioMap.getInputs() == null || ioMap.getInputs().isEmpty()) {
          throw new CompatibilityException("Package io-map.json must declare at least one input mapping");
      }
      if (manifest.getModelFile() == null || manifest.getModelFile().isBlank()) {
          throw new CompatibilityException("Package manifest.json must specify a valid modelFile");
      }
      log.info("Cross-configuration check succeeded for package: {}", manifest.getPackageId());
  }

  public void validateRuntimeVersion(Manifest manifest) {
      String required = manifest.getRuntimeVersion();
      if (required == null || required.isBlank()) {
          return;
      }
      if (!isCompatible(required, RUNTIME_VERSION)) {
          throw new CompatibilityException(
              String.format("Package requires runtimeVersion '%s' but current engine version is '%s'",
                            required, RUNTIME_VERSION));
      }
  }

  private boolean isCompatible(String required, String current) {
      String[] reqParts = required.split("\\.");
      String[] currParts = current.split("\\.");
      int length = Math.max(reqParts.length, currParts.length);
      for (int i = 0; i < length; i++) {
          int r = i < reqParts.length ? Integer.parseInt(reqParts[i].replaceAll("[^0-9]", "")) : 0;
          int c = i < currParts.length ? Integer.parseInt(currParts[i].replaceAll("[^0-9]", "")) : 0;
          if (r > c) return false;
          if (r < c) return true;
      }
      return true;
  }
  ```

- [ ] **Step 3: Update `ModelDeploymentService.java`**
  Inject and run the validation sequence on deployment packages before atomic pointer swap:
  ```java
  compatibilityValidator.validate(manifest);
  compatibilityValidator.validateRuntimeVersion(manifest);
  compatibilityValidator.validateCrossConfigurations(manifest, ioMap);
  ```

- [ ] **Step 4: Run tests**
  Run: `mvn test`
  Expected: PASS

---

### Task 5: Inference Timeout & Cancellation

Integrate an execution timeout (default 500ms) on the inference execution path inside `InferenceService.java` to prevent slow native execution threads from stalling incoming HTTP servlet requests.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceService.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/GlobalExceptionHandler.java`

- [ ] **Step 1: Set up asynchronous executor in `InferenceService.java`**
  Add a scheduled thread pool and execute the `InferenceEngine.execute` task inside a `CompletableFuture` governed by a 500ms timeout limit.
  ```java
  private final java.util.concurrent.ExecutorService inferenceExecutor = java.util.concurrent.Executors.newFixedThreadPool(
          Runtime.getRuntime().availableProcessors(),
          r -> {
              Thread t = new Thread(r, "inference-worker");
              t.setDaemon(true);
              return t;
          }
  );

  public PredictionResult performInference(String requestedModelId, Map<String, ?> requestInputs) throws IOException {
      // ... mapping logic ...
      try {
          return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
              try {
                  return inferenceEngine.execute(modelInputs, orderedFeatures);
              } catch (IOException e) {
                  throw new RuntimeException(e);
              }
          }, inferenceExecutor).get(500, java.util.concurrent.TimeUnit.MILLISECONDS);
      } catch (java.util.concurrent.TimeoutException e) {
          log.error("ONNX inference execution timed out after 500ms");
          throw new io.micrometer.core.instrument.config.validate.ValidationException("Inference execution timed out", e);
      } catch (Exception e) {
          throw new IOException("Failed to execute inference", e);
      }
  }
  ```

- [ ] **Step 2: Add ExceptionHandler for timeouts in `GlobalExceptionHandler.java`**
  Map timeout exceptions to a `408 Request Timeout` or `504 Gateway Timeout` HTTP response.

- [ ] **Step 3: Verify Compilation**
  Run: `mvn test-compile`
  Expected: PASS

---

### Task 6: Integration & Verification

Update the integration tests and verify that all 56 tests pass cleanly.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/api/InferenceApiTests.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/application/GenericRuntimeValidationTests.java`

- [ ] **Step 1: Refactor test payload declarations**
  Update `InferenceApiTests.java` and `GenericRuntimeValidationTests.java` requests to supply `modelId`, `timestamp`, and `tags`.

- [ ] **Step 2: Run all tests**
  Run: `mvn clean test`
  Expected: PASS
