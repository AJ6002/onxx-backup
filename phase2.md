# Phase 2 — Generic Inference Runtime Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement a model-agnostic, thread-safe inference REST API contract that dynamically maps inputs using `io-map.json`, enforces strict runtime compatibility checks, and returns structured errors for missing telemetry tags.

**Architecture:**
1. **Generic API Payload:** The REST endpoint `/api/v1/inference` is refactored to accept a contract specifying `modelId`, `timestamp`, and a flat map of incoming physical `tags`.
2. **Deterministic Validation:** If the requested `modelId` does not match the loaded active model, or if any required tag is missing from the incoming payload, the API returns a structured HTTP 400 Bad Request.
3. **Thread-Safe Concurrent Inference:** The native ONNX `execute` method is made thread-safe by removing the `synchronized` modifier, while model reloading and unloading remain serialized.
4. **Manifest Runtime Compatibility:** The package ingestion phase is extended to validate the package's declared `runtimeVersion` against the runtime's engine version, rejecting incompatible packages.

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
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/CompatibilityValidator.java` (Check declared `runtimeVersion` matches engine version)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/request/PredictionRequest.java` (Refactor to match generic contract structure)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/GlobalExceptionHandler.java` (Add ExceptionHandler for missing tags)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/OnnxInferenceEngine.java` (Remove synchronized from execute; check thread-safety)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/TagMappingEngine.java` (Collect and report all missing tags)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceService.java` (Check modelId matches loaded model version)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java` (Route incoming prediction requests)

---

### Task 1: Refactor API Contract & Implement Missing Tags Exception Handling

Define the common REST DTO contract, create a custom `MissingTagsException`, and update the global exception handler to return the structured 400 response.

**Files:**
- Create: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/exception/MissingTagsException.java`
- Create: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/response/MissingTagsResponse.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/request/PredictionRequest.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/GlobalExceptionHandler.java`

**Interfaces:**
- Consumes: JSON POST payload
- Produces: `MissingTagsResponse` JSON response mapping:
  ```json
  {
    "error": "Missing required tags",
    "missing": ["RPM", "CURRENT"]
  }
  ```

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

Refactor `TagMappingEngine` to validate input completeness and collect missing tags. Update `InferenceService` and `InferenceController` to handle the generic model ID matching check.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/TagMappingEngine.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceService.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java`

**Interfaces:**
- Consumes: `PredictionRequest` parameters
- Produces: Mapped inputs float map or throws `MissingTagsException` / `IllegalArgumentException`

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

- [ ] **Step 3: Update `InferenceService.java`**
  Modify `performInference` to check if `requestedModelId` matches the active package. Reject requests mapping to inactive models:
  ```java
  public PredictionResult performInference(String requestedModelId, Map<String, ?> requestInputs) throws IOException {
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

- [ ] **Step 4: Update `InferenceController.java`**
  Refactor REST mapping to extract modelId and tags:
  ```java
  PredictionResult result = inferenceService.performInference(request.getModelId(), request.getTags());
  ```

- [ ] **Step 5: Run tests and verify they compile**
  Run: `mvn test-compile`
  Expected: PASS

---

### Task 3: Thread-Safe Inference Execution

Remove the `synchronized` keyword from the inference hot path while maintaining serialized model loading.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/OnnxInferenceEngine.java`

- [ ] **Step 1: Refactor `OnnxInferenceEngine.java`**
  Change the `execute` method signature to remove `synchronized`. Ensure the active `session` is read atomically:
  ```java
  @Override
  public PredictionResult execute(Map<String, Float> inputs, java.util.List<String> orderedFeatures) throws IOException {
      OrtSession currentSession;
      synchronized (this) {
          currentSession = this.session;
      }
      if (currentSession == null) {
          throw new IllegalStateException("No active model is loaded in the inference engine");
      }
      // Execute inference concurrently on currentSession without synchronizing the method
      // ...
  }
  ```

- [ ] **Step 2: Run test suite verification**
  Run: `mvn test`
  Expected: PASS

---

### Task 4: Runtime Version Compatibility Check

Add version compatibility tags to `Manifest.java` and implement validation rules in `CompatibilityValidator.java`.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/configuration/Manifest.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/CompatibilityValidator.java`

- [ ] **Step 1: Update `Manifest.java`**
  Add version check properties:
  ```java
  private String runtimeVersion; // e.g. "1.0.0"
  private String modelVersion;   // e.g. "2.1.0"
  ```

- [ ] **Step 2: Add validation logic in `CompatibilityValidator.java`**
  Verify the package's declared `runtimeVersion` is compatible (less than or equal to current runtime `1.0.0`):
  ```java
  private static final String RUNTIME_VERSION = "1.0.0";

  public void validate(Manifest manifest) {
      log.info("Running compatibility validation for package: {}", manifest.getPackageId());

      validateCpuArchitecture();
      validateModelFileExtension(manifest);
      validateManifestVersion(manifest);
      validateRuntimeVersionCompatibility(manifest);

      log.info("Compatibility validation passed for package: {}", manifest.getPackageId());
  }

  private void validateRuntimeVersionCompatibility(Manifest manifest) {
      String required = manifest.getRuntimeVersion();
      if (required == null || required.isBlank()) {
          log.debug("No required runtimeVersion declared in manifest. Skipping compatibility check.");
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

- [ ] **Step 3: Run validation checks**
  Run: `mvn test`
  Expected: PASS

---

### Task 5: Integration & Verification

Update the test suites to match the new API structure and verify E2E status.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/api/InferenceApiTests.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/application/GenericRuntimeValidationTests.java`

- [ ] **Step 1: Refactor `InferenceApiTests.java`**
  Modify all test request creations to supply `modelId`, `timestamp`, and `tags` map, matching the generic structure.
  Assert that missing tag requests return `400 Bad Request` with error `"Missing required tags"` and a `missing` list containing the expected tag keys.

- [ ] **Step 2: Refactor `GenericRuntimeValidationTests.java`**
  Update the mock prediction request payloads to construct the generic schema format.

- [ ] **Step 3: Run full verification suite**
  Run: `mvn clean test`
  Expected: PASS (all 56 test cases compile and run successfully)
