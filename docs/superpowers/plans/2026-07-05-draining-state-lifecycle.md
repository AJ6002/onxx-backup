# Draining State & Sequential Lifecycle Overhaul Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Integrate DRAINING and WARMUP states into the WP500 Edge Runtime lifecycle to ensure memory safety, JNI resource deallocation, and safe concurrency handling.

**Architecture:** We will implement a thread-safe state machine utilizing a Java ReentrantReadWriteLock where incoming inference requests are rejected (returning HTTP 503) if the runtime enters a DRAINING state. The deployment thread blocks on the JNI unload write-lock until active inference read-locks finish, followed by a memory validation gate run after JVM garbage collection.

**Tech Stack:** Java 17, Spring Boot, Spring Security, ONNX Runtime (JNI), JUnit 5, Mockito.

## Global Constraints
* Code must compile cleanly using `mvn clean install -DskipTests`.
* Unit tests must pass using `mvn test`.
* No JNI Native memory leaks or session corruption.
* The WP500 is a Single Active Model Runtime.

---

### Task 1: Expand RuntimeState Enum

**Files:**
* Modify: `wp500-edge-runtime/src/main/java/com/iconnex/edge/domain/RuntimeState.java`
* Test: `wp500-edge-runtime/src/test/java/com/iconnex/edge/domain/ModelDescriptorTests.java`

**Interfaces:**
* Produces: `RuntimeState.DRAINING` and `RuntimeState.WARMUP` enum constants.

- [ ] **Step 1: Write the failing test**
  Add a test to verify the new states can be converted to strings and exist in the enum:
  ```java
  // In ModelDescriptorTests.java
  @org.junit.jupiter.api.Test
  public void testNewStatesExist() {
      assertNotNull(com.iconnex.edge.domain.RuntimeState.valueOf("DRAINING"));
      assertNotNull(com.iconnex.edge.domain.RuntimeState.valueOf("WARMUP"));
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=ModelDescriptorTests`
  Expected: FAIL with compilation error (cannot find symbol DRAINING, WARMUP).

- [ ] **Step 3: Write minimal implementation**
  Add the enum values to `RuntimeState.java`:
  ```java
  // In RuntimeState.java
  public enum RuntimeState {
      IDLE,
      UNREGISTERED,
      REGISTERED,
      DOWNLOADING,
      VALIDATING,
      EXTRACTING,
      DEPLOYING,
      DRAINING,
      UNLOADING,
      LOADING,
      WARMUP,
      ACTIVE,
      DEGRADED,
      ROLLBACK_ACTIVE
  }
  ```

- [ ] **Step 4: Run test to verify it passes**
  Run: `mvn test -Dtest=ModelDescriptorTests`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/src/main/java/com/iconnex/edge/domain/RuntimeState.java wp500-edge-runtime/src/test/java/com/iconnex/edge/domain/ModelDescriptorTests.java
  git commit -m "feat: add DRAINING and WARMUP states to RuntimeState enum"
  ```

---

### Task 2: Update Transition Guards in ActiveModelManager

**Files:**
* Modify: `wp500-edge-runtime/src/main/java/com/iconnex/edge/application/ActiveModelManager.java`
* Test: `wp500-edge-runtime/src/test/java/com/iconnex/edge/application/EngineAndLifecycleTests.java`

**Interfaces:**
* Consumes: `RuntimeState.DRAINING`, `RuntimeState.WARMUP`
* Produces: Updated transition rules in `VALID_TRANSITIONS` map.

- [ ] **Step 1: Write the failing test**
  Add a test verifying the new transitions:
  ```java
  // In EngineAndLifecycleTests.java
  @org.junit.jupiter.api.Test
  public void testNewTransitionsAllowed() {
      activeModelManager.setRuntimeState(RuntimeState.ACTIVE);
      assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.DRAINING));
      assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.UNLOADING));
      
      activeModelManager.setRuntimeState(RuntimeState.LOADING);
      assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.WARMUP));
      assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.ACTIVE));
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=EngineAndLifecycleTests#testNewTransitionsAllowed`
  Expected: FAIL with `IllegalStateException: Invalid runtime state transition`

- [ ] **Step 3: Write minimal implementation**
  Modify `VALID_TRANSITIONS` in `ActiveModelManager.java`:
  ```java
  // In ActiveModelManager.java
  private static final java.util.Map<RuntimeState, java.util.Set<RuntimeState>> VALID_TRANSITIONS = java.util.Map.ofEntries(
      java.util.Map.entry(RuntimeState.UNREGISTERED, java.util.Set.of(RuntimeState.REGISTERED, RuntimeState.IDLE, RuntimeState.ACTIVE, RuntimeState.DEGRADED, RuntimeState.DOWNLOADING, RuntimeState.LOADING)),
      java.util.Map.entry(RuntimeState.REGISTERED, java.util.Set.of(RuntimeState.DEPLOYING, RuntimeState.IDLE, RuntimeState.DOWNLOADING)),
      java.util.Map.entry(RuntimeState.IDLE, java.util.Set.of(RuntimeState.DEPLOYING, RuntimeState.REGISTERED, RuntimeState.DOWNLOADING, RuntimeState.LOADING)),
      java.util.Map.entry(RuntimeState.DEPLOYING, java.util.Set.of(RuntimeState.DOWNLOADING, var -> RuntimeState.DEGRADED, RuntimeState.LOADING, RuntimeState.UNLOADING)),
      java.util.Map.entry(RuntimeState.DOWNLOADING, java.util.Set.of(RuntimeState.VALIDATING, RuntimeState.DEGRADED)),
      java.util.Map.entry(RuntimeState.VALIDATING, java.util.Set.of(RuntimeState.EXTRACTING, RuntimeState.LOADING, RuntimeState.DEGRADED)),
      java.util.Map.entry(RuntimeState.EXTRACTING, java.util.Set.of(RuntimeState.DEPLOYING, RuntimeState.VALIDATING, RuntimeState.DEGRADED)),
      java.util.Map.entry(RuntimeState.LOADING, java.util.Set.of(RuntimeState.ACTIVE, RuntimeState.DEGRADED, RuntimeState.WARMUP)),
      java.util.Map.entry(RuntimeState.WARMUP, java.util.Set.of(RuntimeState.ACTIVE, RuntimeState.DEGRADED)),
      java.util.Map.entry(RuntimeState.DRAINING, java.util.Set.of(RuntimeState.UNLOADING, RuntimeState.DEGRADED)),
      java.util.Map.entry(RuntimeState.ACTIVE, java.util.Set.of(RuntimeState.UNLOADING, RuntimeState.DEGRADED, RuntimeState.ROLLBACK_ACTIVE, RuntimeState.UNREGISTERED, RuntimeState.LOADING, RuntimeState.DRAINING)),
      java.util.Map.entry(RuntimeState.UNLOADING, java.util.Set.of(RuntimeState.IDLE, RuntimeState.DEGRADED, RuntimeState.UNREGISTERED, RuntimeState.LOADING)),
      java.util.Map.entry(RuntimeState.DEGRADED, java.util.Set.of(RuntimeState.IDLE, RuntimeState.DEPLOYING, RuntimeState.UNLOADING, RuntimeState.ROLLBACK_ACTIVE, RuntimeState.DOWNLOADING, RuntimeState.DRAINING)),
      java.util.Map.entry(RuntimeState.ROLLBACK_ACTIVE, java.util.Set.of(RuntimeState.ACTIVE, RuntimeState.DEGRADED, RuntimeState.IDLE))
  );
  ```

- [ ] **Step 4: Run test to verify it passes**
  Run: `mvn test -Dtest=EngineAndLifecycleTests#testNewTransitionsAllowed`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/src/main/java/com/iconnex/edge/application/ActiveModelManager.java wp500-edge-runtime/src/test/java/com/iconnex/edge/application/EngineAndLifecycleTests.java
  git commit -m "feat: add valid transitions for DRAINING and WARMUP states"
  ```

---

### Task 3: Integrate Draining & Warmup Lifecycle Sequence

**Files:**
* Modify: `wp500-edge-runtime/src/main/java/com/iconnex/edge/application/ActiveModelManager.java`

**Interfaces:**
* Consumes: `verifyMemoryAvailable()`, `runWarmup()`, `engine.unloadModel()`
* Produces: Sequential unload-to-draining model promotion logic.

- [ ] **Step 1: Write the failing test**
  We will modify `EngineAndLifecycleTests.java` to verify that `DRAINING` is set before unloading:
  ```java
  // In EngineAndLifecycleTests.java
  @org.junit.jupiter.api.Test
  public void testUnloadSequenceTogglesDraining() throws IOException {
      // Set initial active state
      activeModelManager.setRuntimeState(RuntimeState.ACTIVE);
      
      // Load model mock behavior triggers verify state
      doAnswer(invocation -> {
          assertEquals(RuntimeState.DRAINING, activeModelManager.getRuntimeState());
          return null;
      }).when(inferenceEngine).unloadModel();

      // Trigger promotion with mock active Package
      EdgePackage package1 = EdgePackage.builder()
              .version(ModelVersion.builder().packageId("test-pkg").packageVersion("1.0.0").modelVersionId("model.onnx").build())
              .extractionPath(Paths.get("x:/dummy"))
              .build();
              
      activeModelManager.primeActiveModel(package1, null);
      activeModelManager.loadModel(package1, Paths.get("x:/dummy/model.onnx"), inferenceEngine);
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=EngineAndLifecycleTests#testUnloadSequenceTogglesDraining`
  Expected: FAIL with transition assertion failure (since state is currently set straight to UNLOADING).

- [ ] **Step 3: Write minimal implementation**
  Modify `loadAndPersistPointers()` in `ActiveModelManager.java` to set `DRAINING` before unload, `UNLOADING` after unload, and `WARMUP` before running warm-up:
  ```java
  // In ActiveModelManager.java (inside loadAndPersistPointers)
  // ── Step 0: Enforce Single Active Model sequential lifecycle ───────────
  if (currentActive != null) {
      log.info("[PROMOTE] Transitioning to DRAINING. Waiting for active inferences to complete.");
      setRuntimeState(RuntimeState.DRAINING);
      engine.unloadModel();
      
      setRuntimeState(RuntimeState.UNLOADING);
      activePackage.set(null);
      activeIoMap.set(null);
      System.gc();
      
      verifyMemoryAvailable(); // Recheck memory gate after GC deallocation
      setRuntimeState(RuntimeState.IDLE);
  } else {
      // Gate check if no active package previously loaded
      verifyMemoryAvailable();
  }

  setRuntimeState(RuntimeState.LOADING);
  String newPkgId = packageToLoad.getVersion().getPackageId();

  // ── Step 1: JNI load ───────────────────────────────────────────────────
  log.info("[PROMOTE] Loading model into ONNX JNI session: {}", newPkgId);
  try {
      engine.loadModel(modelFilePath);
  } catch (Throwable t) {
      log.error("[PROMOTE] JNI model load failed for package: {}", newPkgId, t);
      setRuntimeState(RuntimeState.DEGRADED);
      throw new IOException("JNI load failed for package: " + newPkgId, t);
  }

  // ── Step 2: Warm-up inference (#20) ────────────────────────────────────
  log.info("[PROMOTE] Running warm-up inference for package: {}", newPkgId);
  setRuntimeState(RuntimeState.WARMUP);
  try {
      runWarmup(engine, ioMap);
  } catch (Throwable t) {
      log.error("[PROMOTE] Warm-up inference failed — aborting promotion: {}", newPkgId, t);
      engine.unloadModel();
      setRuntimeState(RuntimeState.DEGRADED);
      throw new IOException("Warm-up inference failed — model not promoted: " + newPkgId, t);
  }
  ```

- [ ] **Step 4: Run test to verify it passes**
  Run: `mvn test -Dtest=EngineAndLifecycleTests#testUnloadSequenceTogglesDraining`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/src/main/java/com/iconnex/edge/application/ActiveModelManager.java wp500-edge-runtime/src/test/java/com/iconnex/edge/application/EngineAndLifecycleTests.java
  git commit -m "feat: integrate DRAINING and WARMUP lifecycle sequence into ActiveModelManager"
  ```

---

### Task 4: Update Inference Controller State Checks

**Files:**
* Modify: `wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java`
* Test: `wp500-edge-runtime/src/test/java/com/iconnex/edge/api/InferenceApiTests.java`

**Interfaces:**
* Consumes: `activeModelManager.getRuntimeState()`
* Produces: Strict state validation on inference entry gate.

- [ ] **Step 1: Write the failing test**
  Add a test to verify that inferences are rejected when the state is `DRAINING` or `ROLLBACK_ACTIVE` is allowed:
  ```java
  // In InferenceApiTests.java
  @Test
  public void testInferenceRejectedWhenDraining() throws Exception {
      when(activeModelManager.getRuntimeState()).thenReturn(RuntimeState.DRAINING);

      PredictionRequest request = PredictionRequest.builder()
              .deviceId("test-device")
              .timestamp("2026-07-02T12:00:00Z")
              .tags(java.util.Map.of("Test_Reg_1", 25.0f))
              .build();

      mockMvc.perform(post("/api/v1/inference")
              .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
              .content(objectMapper.writeValueAsString(request)))
              .andExpect(status().isServiceUnavailable());
  }
  ```

- [ ] **Step 2: Run test to verify it fails**
  Run: `mvn test -Dtest=InferenceApiTests#testInferenceRejectedWhenDraining`
  Expected: FAIL with status expected `<503>` but was `<200>` (since DRAINING is not currently rejected).

- [ ] **Step 3: Write minimal implementation**
  Modify `InferenceController.java` to accept inferences *only* when the state is `ACTIVE` or `ROLLBACK_ACTIVE`:
  ```java
  // In InferenceController.java
  @PostMapping
  public ResponseEntity<PredictionResponse> executeInference(@Valid @RequestBody PredictionRequest request) throws IOException {
      RuntimeState currentState = activeModelManager.getRuntimeState();
      if (currentState != com.iconnex.edge.domain.RuntimeState.ACTIVE 
              && currentState != com.iconnex.edge.domain.RuntimeState.ROLLBACK_ACTIVE) {
          return ResponseEntity.status(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE).build();
      }
  ```

- [ ] **Step 4: Run test to verify it passes**
  Run: `mvn test -Dtest=InferenceApiTests#testInferenceRejectedWhenDraining`
  Expected: PASS

- [ ] **Step 5: Commit**
  ```bash
  git add wp500-edge-runtime/src/main/java/com/iconnex/edge/api/controller/InferenceController.java wp500-edge-runtime/src/test/java/com/iconnex/edge/api/InferenceApiTests.java
  git commit -m "feat: reject inference calls when in DRAINING or non-active states"
  ```

---

### Task 5: Update Web Dashboard Timeline

**Files:**
* Modify: `mock-control-plane/src/main/resources/static/app.js`

- [ ] **Step 1: Modify stateSequence mappings**
  Open `app.js` and add mappings for `DRAINING` and `WARMUP` to their corresponding timeline steps:
  ```javascript
  // In app.js (inside updatePipelineProgress)
  // Map states to sequence indices
  const stateSequence = {
      'DOWNLOADING': 0,
      'VALIDATING': 1,
      'EXTRACTING': 2,
      'DRAINING': 3,   // Map DRAINING to step 3 (Unload Old Session)
      'UNLOADING': 3,
      'LOADING': 4,
      'WARMUP': 4,     // Map WARMUP to step 4 (Load New Session)
      'DEPLOYING': 4,
      'ACTIVE': 5,
      'SUCCESS': 5
  };
  ```

- [ ] **Step 2: Commit**
  ```bash
  git add mock-control-plane/src/main/resources/static/app.js
  git commit -m "feat: map DRAINING and WARMUP states in dashboard timeline progress"
  ```
