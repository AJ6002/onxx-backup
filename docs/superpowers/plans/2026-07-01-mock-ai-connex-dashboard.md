# Mock AI ConneX Dashboard & Control Plane Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Create a lightweight, visually premium HTML5/JS Frontend Dashboard served directly from the Spring Boot static resources, and enhance the Mock Control Plane to support both the new dashboard APIs and legacy runtime API aliases.

## AI ConneX Design Responsibilities Mapped

To ensure strict alignment with the Control Plane design boundaries, the implementation satisfies the following responsibilities:
- **Create deployment package & Upload package to S3:** Simulated by local ZIP files in the `/packages` folder, served dynamically by `PackageHostingController`.
- **Store deployment metadata & Create `deploymentRefId`:** The backend generates deployment references (`DEPLOY-001`, `DEPLOY-002`) and stores their manifest configurations in-memory.
- **Return signed S3 URL:** Resolved manifests return mock-signed download URLs appending simulated verification tokens (e.g. `?token=simulated-signed-token-...`).
- **Tell WP500 which model to deploy & Trigger deployment:** The Dashboard UI calls the WP500 Edge Runtime's `/api/v1/deployments/install` API with the generated `deploymentRefId`.
- **Monitor deployment status:** Exposes status retrieval APIs so the Dashboard UI can display installation phases (`DOWNLOADING`, `VALIDATING`, `ACTIVE`).
- **Receive heartbeat & audit events:** Backend endpoints ingest periodic device registration, status updates, metrics, and lifecycle audit logs.
- **Manage versions/rollback:** The metadata catalog tracks multiple versions (`motor-power-v1`, `anomaly-detection-v1`) to support new rollouts and active slot rollbacks.

**Architecture:**
The Frontend Dashboard is served as static resources by the Spring Boot backend (`mock-control-plane`). The backend maintains deployment manifests under a local registry directory. S3 packages are simulated by serving static files from the local `packages/` repository directory.

```text
  +-----------------------------------------------------------+
  |              Mock Control Plane (Port 8082)               |
  |                                                           |
  |  +--------------------+       +------------------------+  |
  |  | HTML5/JS Dashboard |◄─────►| MockDeploymentContr.   |  |
  |  | (static/index.html)|       | (Models/Deployments)   |  |
  |  +--------------------+       +-----------┬------------+  |
  |                                           │               |
  +-------------------------------------------┼---------------+
                                              │ HTTP
                                              ▼
                                  +-----------------------+
                                  |  WP500 Edge Runtime   |
                                  |      (Port 8081)      |
                                  +-----------------------+
```

**Tech Stack:** Java 17, Spring Boot 3.3.0, Vanilla HTML5 / Vanilla CSS (Modern CSS Custom Properties, sleek dark-mode aesthetics), ES6 Javascript.

## Global Constraints
- Target Java version: 17
- Spring Boot version: 3.3.0
- Backend Port: `8082`
- Root package path: `com.iconnex.mock`
- Dashboard files served statically under `/static/` or root `/`.
- Maintain API compatibility with existing WP500 Edge Runtime calls.

---

## File Structure

### New Files to Create
- `x:/TAS/onxx/mock-control-plane/src/main/resources/static/index.html` (Single-page Web Dashboard UI structure)
- `x:/TAS/onxx/mock-control-plane/src/main/resources/static/app.css` (Glassmorphism & premium dark mode styling)
- `x:/TAS/onxx/mock-control-plane/src/main/resources/static/app.js` (Reactive API polling and deployment triggers)
- `x:/TAS/onxx/mock-control-plane/src/main/resources/package-catalog.json` (Pre-configured catalog of available models)

### Files to Modify
- `x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/controller/MockDeploymentController.java` (Expose REST endpoints for models list, dynamic deployments generation, status logging, and heartbeat monitoring)

---

### Task 1: Build the Backend API Extensions in Mock Control Plane

Expose the new dashboard endpoints and map appropriate aliases in `MockDeploymentController` to support both the dashboard frontend and the WP500 Edge Runtime.

**Files:**
- Modify: `x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/controller/MockDeploymentController.java`
- Create: `x:/TAS/onxx/mock-control-plane/src/main/resources/package-catalog.json`

- [ ] **Step 1: Create `package-catalog.json` catalog**
  Create the catalog file mapping models:
  ```json
  [
    {
      "modelId": "motor-power-v1",
      "name": "Motor Power Prediction",
      "version": "1.0.0",
      "checksum": "8a29f4a13e66e08d48bd258a59e16fa872d3a94114b01c80c1395da985fc375b",
      "description": "Predicts motor power consumption based on temperature and speed sensors."
    },
    {
      "modelId": "anomaly-detection-v1",
      "name": "IsolationForest Anomaly Detector",
      "version": "1.0.0",
      "checksum": "50511e93df30a943bc5c1cec6fd005d4e401c9a3e7effea14f232542fc75f0bb",
      "description": "Unsupervised anomaly detection for machine telemetry."
    }
  ]
  ```

- [ ] **Step 2: Add Available Models endpoint in `MockDeploymentController.java`**
  Implement the `GET /api/v1/models` endpoint reading from the catalog file.
  ```java
      @GetMapping("/models")
      public ResponseEntity<org.springframework.core.io.Resource> getAvailableModels() {
          return ResponseEntity.ok()
                  .contentType(MediaType.APPLICATION_JSON)
                  .body(new org.springframework.core.io.ClassPathResource("package-catalog.json"));
      }
  ```

- [ ] **Step 3: Add Create Deployment endpoint in `MockDeploymentController.java`**
  Implement the `POST /api/v1/deployments` endpoint to create a new deployment reference in-memory.
  ```java
      private final ConcurrentHashMap<String, Map<String, Object>> dynamicDeployments = new ConcurrentHashMap<>();
      private int deploymentCounter = 1;

      @PostMapping("/deployments")
      public synchronized ResponseEntity<Map<String, Object>> createDeployment(@RequestBody Map<String, String> payload) {
          String modelId = payload.get("modelId");
          String refId = String.format("DEPLOY-%03d", deploymentCounter++);

          Map<String, Object> manifest = new HashMap<>();
          manifest.put("deploymentRefId", refId);
          manifest.put("modelId", modelId);
          manifest.put("packageId", modelId);
          manifest.put("version", "1.0.0");
          manifest.put("packageVersion", "1.0.0");
          manifest.put("modelVersion", "1.0.0");

          String checksum = "motor-power-v1".equals(modelId)
                  ? "8a29f4a13e66e08d48bd258a59e16fa872d3a94114b01c80c1395da985fc375b"
                  : "50511e93df30a943bc5c1cec6fd005d4e401c9a3e7effea14f232542fc75f0bb";
          String filename = "motor-power-v1".equals(modelId) ? "motor-power-v1.zip" : "anomaly-detection-v1.0.0.zip";

          manifest.put("packageUrl", "http://localhost:8082/packages/" + filename);
          manifest.put("checksum", checksum);

          Map<String, Object> artifact = new HashMap<>();
          artifact.put("url", "http://localhost:8082/packages/" + filename);
          artifact.put("checksum", checksum);
          manifest.put("artifact", artifact);

          dynamicDeployments.put(refId, manifest);
          log.info("[MOCK] Created dynamic deployment: {} -> {}", refId, modelId);
          return ResponseEntity.ok(Map.of("deploymentRefId", refId));
      }
  ```

- [ ] **Step 4: Update Resolve Deployment endpoint to search dynamic mapping**
  Modify `getDeploymentByReference` to check `dynamicDeployments` first, falling back to static classpath files.
  Add mapping support for `@GetMapping({"/deployments/{deploymentRefId}", "/deployments/by-reference/{deploymentRefId}"})`.

- [ ] **Step 5: Map Status and Heartbeat alias endpoints**
  Add aliases for status and heartbeat:
  - `POST /api/v1/runtime/deployment-status` (alias for `/deployments/status`)
  - `POST /api/v1/runtime/heartbeat` (alias for `/runtime/health`)

- [ ] **Step 6: Verify Backend Compilation**
  Run: `mvn clean test-compile` inside `mock-control-plane`.
  Expected: BUILD SUCCESS

---

### Task 2: Build the Web UI Dashboard

Create a beautiful dark-mode single-page HTML5 application using modern Vanilla CSS (glassmorphism look) and vanilla ES6 Javascript.

**Files:**
- Create: `x:/TAS/onxx/mock-control-plane/src/main/resources/static/index.html`
- Create: `x:/TAS/onxx/mock-control-plane/src/main/resources/static/app.css`
- Create: `x:/TAS/onxx/mock-control-plane/src/main/resources/static/app.js`

- [ ] **Step 1: Write `index.html` structure**
  Provide a dashboard container with sections: "Available Models catalog", "Active Runtime Node State", "Deployment Actions History", and "Recent Heartbeat Metrics".
  Include imports for `app.css` and `app.js`.

- [ ] **Step 2: Write `app.css` styles**
  Apply premium typography (Google Font Inter), grid layout, glowing status pills, glassmorphism borders, and active status animations.

- [ ] **Step 3: Write `app.js` logic**
  Implement:
  - Polling `/api/v1/internal/registry` (fetching registration) and `/api/v1/internal/deployments/status` to show online state.
  - POST request trigger to `/api/v1/deployments` when the Deploy button is clicked.
  - Triggering `/api/v1/deployments/install` on the Edge Runtime (port `8081`) when a new deployment is created, establishing E2E simulation.

- [ ] **Step 4: Boot and verify E2E flow**
  Launch mock control plane and runtime, open `http://localhost:8082/` in the browser, and click Deploy to verify the entire flow.
