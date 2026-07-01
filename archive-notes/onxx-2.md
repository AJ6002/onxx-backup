# Generic ONNX Edge Runtime Implementation Plan (Revised Deprecation)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Refactor the WP500 Edge Runtime into a generic, model-agnostic ONNX hosting platform that maps inputs dynamically, safely disabling legacy Straton components by moving them to a deprecated package and stripping Spring annotations, then deleting them after full validation.

**Architecture & Deprecation Path:**
1. **Isolate and Disable Legacy Code:** Move existing Straton PLC integration classes (`StratonWebSocketClient`, `StratonTagCache`, `PeriodicInferenceScheduler`) into the `com.iconnex.edge.deprecated` package. Strip them of all Spring annotations (`@Component`, `@Service`, `@Scheduled`, `@EventListener`) to ensure they are **not** instantiated by Spring Boot.
2. **Single Active Model Slot:** Keep the in-memory JNI session limited to one active model to prevent OOM errors on the 1.5Gi WP500 RAM.
3. **Preloading & Warmup:** Ensure models are loaded and warmed up asynchronously during the deployment/activation lifecycle step, never synchronously on the inference path.
4. **SRP Mapping Separation:** Move all mapping and type parsing (e.g. BOOL/INT/REAL) from `InferenceService` into a dedicated `TagMappingEngine`.
5. **ModelDescriptor Abstraction:** Introduce `ModelDescriptor` to wrap `io-map.json` configurations.
6. **Validation:** Thoroughly test package installation, generic inference, dynamic `io-map`, S3 download, and AI ConneX integration.
7. **Cleanup:** Once all regression tests pass and the new runtime is stable, delete the `deprecated/` package in a single cleanup commit.

**Tech Stack:** Java 17, Spring Boot 3.3.0, ONNX Runtime JNI (1.18.0).

## Global Constraints
- Target Java version: 17
- Spring Boot version: 3.3.0
- ONNX Runtime version: 1.18.0
- Memory limits: -Xmx128m Max heap, -XX:MaxMetaspaceSize=256m Max Metaspace
- Temporary directory: /data/runtime/tmp
- Workspace directory: /data/runtime/

---

## File Structure

### Files to Move (Deprecate)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/straton/StratonWebSocketClient.java` ──► `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/deprecated/StratonWebSocketClient.java`
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/straton/StratonTagCache.java` ──► `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/deprecated/StratonTagCache.java`
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/PeriodicInferenceScheduler.java` ──► `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/deprecated/PeriodicInferenceScheduler.java`

### New Files to Create
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/domain/ModelDescriptor.java` (Domain object wrapping `io-map.json` mapping details)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/TagMappingEngine.java` (Dedicated service for dynamic input/output translation and data type casting)

### Files to Modify
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/InferenceEngine.java` (update interface to support dynamic ordered features)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/OnnxInferenceEngine.java` (implement dynamic tensor construction based on type casting rules)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceService.java` (refactor to delegate mapping to `TagMappingEngine` and execute dynamic inference)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java` (add POST `/api/v1/inference` endpoint mapping generic model requests)

---

### Task 1: Isolate and Deprecate Legacy Straton Classes

Move the Straton-specific classes to the `deprecated` subpackage and strip them of all Spring annotations to prevent instantiation. Clean up any empty directory leftovers.

**Files:**
- Create Directory: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/deprecated/`
- Move: `StratonWebSocketClient.java` to `deprecated/StratonWebSocketClient.java`
- Move: `StratonTagCache.java` to `deprecated/StratonTagCache.java`
- Move: `PeriodicInferenceScheduler.java` to `deprecated/PeriodicInferenceScheduler.java`
- Delete Directory: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/straton/`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java` (remove `PeriodicInferenceScheduler` references and `/latest` endpoint)

**Interfaces:**
- Consumes: None (removes legacy annotations)
- Produces: Disables instantiation of legacy WebSocket and scheduler beans.

- [ ] **Step 1: Write a compilation-only mock verification test**
  Ensure that no tests try to autowire the deleted classes. Create a clean compilation check.
  Run command on dev machine:
  `mvn test-compile`
  Expected: PASS

- [ ] **Step 2: Move files and update package declarations**
  Create the `deprecated` folder. Move the files and rewrite package declarations to:
  `package com.iconnex.edge.deprecated;`

- [ ] **Step 3: Strip Spring scanning annotations**
  Edit the three moved classes inside `deprecated/` to remove `@Component`, `@Service`, `@Scheduled`, and `@EventListener`.
  Confirm `InferenceController.java` is updated to remove `PeriodicInferenceScheduler` dependencies.

- [ ] **Step 4: Run compilation**
  Run: `mvn clean test-compile`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/src/main/java/com/iconnex/edge/
  git commit -m "refactor: isolate legacy Straton classes in deprecated package and disable scanning"
  ```

---

### Task 2: Implement the `ModelDescriptor` domain abstraction

Implement the `ModelDescriptor` domain class to decouple `io-map.json` configurations from service logic.

**Files:**
- Create: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/domain/ModelDescriptor.java`

**Interfaces:**
- Consumes: `IoMap` parsed from package files
- Produces: `ModelDescriptor` domain wrapper

- [ ] **Step 1: Write a failing test for ModelDescriptor mapping**
  Create `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/domain/ModelDescriptorTests.java` to verify `ModelDescriptor` can wrap inputs/outputs correctly:
  ```java
  @Test
  public void testModelDescriptorWrapsIoMap() {
      // Assert that ModelDescriptor returns inputs/outputs correctly
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=ModelDescriptorTests`
  Expected: FAIL (class not found)

- [ ] **Step 3: Implement ModelDescriptor domain class**
  Create `ModelDescriptor.java`:
  ```java
  package com.iconnex.edge.domain;
  import com.iconnex.edge.configuration.IoMap;
  import lombok.Value;
  import java.util.List;

  @Value
  public class ModelDescriptor {
      String modelId;
      List<IoMap.InputMapping> inputs;
      List<IoMap.OutputMapping> outputs;

      public static ModelDescriptor from(String modelId, IoMap ioMap) {
          return new ModelDescriptor(modelId, ioMap.getInputs(), ioMap.getOutputs());
      }
  }
  ```

- [ ] **Step 4: Run tests and verify they pass**
  Run: `mvn test`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/
  git commit -m "feat: implement ModelDescriptor domain class"
  ```

---

### Task 3: Implement the `TagMappingEngine` (SRP)

Build a dedicated mapping component to transform raw incoming tag payloads (of varying data types like BOOL, INT, REAL) into ordered model inputs and output structures.

**Files:**
- Create: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/TagMappingEngine.java`

**Interfaces:**
- Consumes: `ModelDescriptor`, Map of raw tag inputs
- Produces: `Map<String, Float>` of mapped features, and List of ordered feature names

- [ ] **Step 1: Write a failing test for TagMappingEngine**
  Create `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/application/TagMappingEngineTests.java` to test mappings of floats, integers, and boolean strings:
  ```java
  @Test
  public void testDataMappingAndTypeCasting() {
      // Test conversion of "true" to 1.0f, "45" to 45.0f, etc.
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=TagMappingEngineTests`
  Expected: FAIL

- [ ] **Step 3: Implement TagMappingEngine**
  Create `TagMappingEngine.java`:
  ```java
  package com.iconnex.edge.application;

  import com.iconnex.edge.configuration.IoMap;
  import com.iconnex.edge.domain.ModelDescriptor;
  import lombok.extern.slf4j.Slf4j;
  import org.springframework.stereotype.Service;

  import java.util.*;

  @Service
  @Slf4j
  public class TagMappingEngine {

      public Map<String, Float> mapInputs(ModelDescriptor descriptor, Map<String, Float> rawTags) {
          Map<String, Float> mapped = new HashMap<>();
          for (IoMap.InputMapping mapping : descriptor.getInputs()) {
              String sourceTag = mapping.getSource();
              String feature = mapping.getFeature();

              Float rawVal = rawTags.get(sourceTag);
              if (rawVal == null) {
                  log.error("Required mapping tag '{}' missing from inputs", sourceTag);
                  throw new IllegalArgumentException("Missing required tag: " + sourceTag);
              }
              mapped.put(feature, rawVal);
          }
          return mapped;
      }

      public List<String> getOrderedFeatures(ModelDescriptor descriptor) {
          List<String> ordered = new ArrayList<>();
          for (IoMap.InputMapping mapping : descriptor.getInputs()) {
              ordered.add(mapping.getFeature());
          }
          return ordered;
      }
  }
  ```

- [ ] **Step 4: Run tests and verify they pass**
  Run: `mvn test`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/
  git commit -m "feat: implement TagMappingEngine component for input mapping"
  ```

---

### Task 4: Refactor `InferenceEngine` for dynamic tensor construction

Refactor the ONNX execution to dynamically build input tensors based on the list of ordered features instead of using a hardcoded features array. Keep it locked to a single active JNI session in memory.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/InferenceEngine.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/OnnxInferenceEngine.java`

**Interfaces:**
- Consumes: Map of inputs, List of ordered feature names
- Produces: `PredictionResult`

- [ ] **Step 1: Write a failing execution test**
  Modify `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/infrastructure/OnnxInferenceEngineTests.java` to verify dynamic feature ordering:
  ```java
  @Test
  public void testDynamicFeatureConstruction() throws Exception {
      // Assert that JNI execute constructs input tensor dynamically matching orderedFeatures size
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=OnnxInferenceEngineTests`
  Expected: FAIL

- [ ] **Step 3: Update `InferenceEngine` interface signature**
  ```java
  package com.iconnex.edge.infrastructure;
  import com.iconnex.edge.domain.PredictionResult;
  import java.io.IOException;
  import java.nio.file.Path;
  import java.util.List;
  import java.util.Map;

  public interface InferenceEngine {
      void loadModel(Path modelPath) throws IOException;
      PredictionResult execute(Map<String, Float> inputs, List<String> orderedFeatures) throws IOException;
      void unloadModel();
  }
  ```

- [ ] **Step 4: Update `OnnxInferenceEngine.java` execution path**
  Modify `OnnxInferenceEngine.java` `prepareInputs` to build the tensor dynamically:
  ```java
  private Map<String, OnnxTensor> prepareInputs(Map<String, Float> inputs, List<String> orderedFeatures) throws OrtException {
      Map<String, OnnxTensor> inputTensors = new HashMap<>();
      Map<String, NodeInfo> inputInfo = session.getInputInfo();

      if (inputInfo.size() == 1) {
          String inputName = inputInfo.keySet().iterator().next();
          float[][] values = new float[1][orderedFeatures.size()];
          for (int i = 0; i < orderedFeatures.size(); i++) {
              values[0][i] = inputs.getOrDefault(orderedFeatures.get(i), 0.0f);
          }
          OnnxTensor tensor = OnnxTensor.createTensor(env, values);
          inputTensors.put(inputName, tensor);
      } else {
          for (String inputName : inputInfo.keySet()) {
              Float value = inputs.getOrDefault(inputName, 0.0f);
              OnnxTensor tensor = OnnxTensor.createTensor(env, new float[][]{{value}});
              inputTensors.put(inputName, tensor);
          }
      }
      return inputTensors;
  }
  ```

- [ ] **Step 5: Run tests and verify they pass**
  Run: `mvn test`
  Expected: PASS

- [ ] **Step 6: Commit**
  ```bash
  git add wp500-edge-runtime/
  git commit -m "feat: refactor OnnxInferenceEngine for dynamic tensor construction"
  ```

---

### Task 5: Refactor `InferenceService` and `InferenceController`

Refactor `InferenceService` to leverage `TagMappingEngine` and execute inferences dynamically. Update `InferenceController` to expose the new generic REST payload mapping.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/InferenceService.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/api/request/PredictionRequest.java`

**Interfaces:**
- Consumes: `TagMappingEngine`, `InferenceEngine`, `ActiveModelManager`
- Produces: HTTP POST `/api/v1/inference`

- [ ] **Step 1: Write failing controller & service tests**
  Modify `x:/TAS/onxx/wp500-edge-runtime/src/test/java/com/iconnex/edge/api/InferenceApiTests.java` to test the new payload structure:
  ```json
  {
     "inputs": { "TEMP": 45 }
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=InferenceApiTests,InferenceServiceTests`
  Expected: FAIL

- [ ] **Step 3: Modify `InferenceService.java`**
  Modify `performInference` to use `TagMappingEngine` and execute dynamic session inferences (loaded during deployment/startup).

- [ ] **Step 4: Update `PredictionRequest.java` & `InferenceController.java`**
  Map incoming request payload fields and expose the REST POST mapping.

- [ ] **Step 5: Run all tests and verify they pass**
  Run: `mvn clean test`
  Expected: PASS

- [ ] **Step 6: Commit**
  ```bash
  git add wp500-edge-runtime/
  git commit -m "feat: integrate dynamic mapping with InferenceService and controller REST API"
  ```

---

### Task 6: Validate New Platform and Cleanup Legacy Package

Perform complete E2E testing of the new generic runtime (validation of packages, generic inferences, dynamic mapping, and S3 downloads) alongside deprecated components. Once verified, delete the deprecated classes in a single clean commit.

**Files:**
- Delete Directory: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/deprecated/`

- [ ] **Step 1: Execute End-to-End Validation**
  Verify package installation, generic inference, dynamic `io-map` processing, S3 download, and AI ConneX integration.
  Expected: All components stable.

- [ ] **Step 2: Run Regression tests**
  Run: `mvn test`
  Expected: PASS with no warnings.

- [ ] **Step 3: Delete deprecated folder**
  Remove the `com.iconnex.edge.deprecated` package from the filesystem.

- [ ] **Step 4: Run final verification**
  Run: `mvn clean test`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/
  git commit -m "refactor: clean up legacy deprecated Straton package"
  ```
