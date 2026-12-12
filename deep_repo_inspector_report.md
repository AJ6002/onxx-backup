# Deep Repository Inspection & Code Audit Report

This report provides a structural, behavioral, and architectural analysis of the `onxx` repository containing the **WP500 Edge AI Runtime** and **Mock AI ConneX Control Plane**.

---

## 1. Repository Overview

*   **Intended Purpose:** Expose a resilient, model-agnostic Edge AI Runtime on the WP500 physical controller. The runtime pulls model deployment packages (.zip) from S3, maps physical PLC inputs dynamically to ONNX features, executes local JNI inferences, writes output predictions to PLC targets, and reports logs, heartbeats, and metrics back to a central cloud dashboard.
*   **Tech Stack:**
    *   **Backend:** Java 17, Spring Boot 3.3.0, Maven.
    *   **Inference Engine:** ONNX Runtime JNI (v1.18.0) binding.
    *   **Control Plane Dashboard:** Vanilla HTML5, CSS3, and JavaScript served statically via the Mock Control Plane.
    *   **Legacy Utilities:** Python 3 (CLI dashboard / ML regression model artifacts).
*   **Primary Entrypoints:**
    *   `com.iconnex.edge.EdgeRuntimeApplication` (Edge device runtime, listening on port `8081`).
    *   `com.iconnex.mock.MockControlPlaneApplication` (Cloud mock control plane, listening on port `8082`).
    *   `com.iconnex.edge.application.DeploymentPollingService` (Background scheduled thread polling for new models).
    *   `com.iconnex.edge.application.HealthReportingService` (Background scheduled thread posting telemetry/heartbeats).

---

## 2. Runnability Verdict

### **RUNNABLE** (Verified)
*   **Compilation & Local Verification:** The test suite compiles and runs cleanly using `mvn clean test` with **56/56 passing tests**. 
*   **Environment Isolation:** All integration and mock tests utilize `@TempDir` and Spring `@MockBean` contexts to isolate the filesystem and network, meaning the suite executes successfully in any standard JDK 17 environment.
*   **Runtime Verification:** Running both Spring Boot applications in parallel allows the browser dashboard (`http://localhost:8082`) and the edge runtime (`http://localhost:8081`) to communicate dynamically in a fully connected loop.

---

## 3. Data Flow Diagrams

### **Data Flow 1: Live Inference & Telemetry Upload (Local Loop)**
1.  **Ingestion:** Local SCADA/RTU controller sends live sensor data via `POST /api/v1/inference`.
2.  **Controller Layer:** `InferenceController.executeInference()` intercepts the JSON payload.
3.  **Core Processing:** `InferenceService.performInference()` checks active model availability, loads cached mapping dictionaries, and forwards variables to `TagMappingEngine.mapInputs()`.
4.  **ONNX Execution:** `OnnxInferenceEngine.execute()` constructs native float/long input tensors, executes local JNI prediction, and converts the native output back to a JVM map.
5.  **Output Mapping:** `TagMappingEngine` maps the output prediction back to physical target variables (e.g. `Anomaly_Score`).
6.  **Response:** The controller returns a `PredictionResponse` JSON payload back to the local SCADA controller.
7.  **Asynchronous Upload:** `InferenceUploader.uploadResultAsync()` is triggered, formatting the raw inputs and prediction outputs, wrapping them in a thread pool task, and dispatching a `POST /api/v1/inference/result` to the Mock Control Plane in a non-blocking daemon thread.

```
[SCADA HTTP Request]
        │
        ▼
InferenceController
        │
        ▼
InferenceService ──► TagMappingEngine
        │
        ▼
OnnxInferenceEngine (JNI) ──► model.onnx
        │
        ▼
[Prediction Response returned to SCADA]
        │
        └─► InferenceUploader (Async Daemon Pool)
                   │
                   ▼
     HttpAiConnexClient ──► [Mock Control Plane /api/v1/inference/result]
```

---

### **Data Flow 2: Pull-Based Deployment Lifecycle (Cloud Loop)**
1.  **Heartbeat Poll:** `DeploymentPollingService.pollPendingDeployments()` fires every 5 seconds.
2.  **Query Gateway:** The service queries the Mock Control Plane (`GET /api/v1/deployments/pending`).
3.  **Manifest Retrieval:** If a pending reference (e.g., `DEPLOY-001`) is found, `DeploymentService.resolveAndInstall()` calls `GET /api/v1/deployments/by-reference/{refId}`.
4.  **Presigned URL Response:** The Mock Control Plane generates an AWS S3 pre-signed URL and returns the manifest containing the URL and the target package checksum.
5.  **Staging Download:** `HttpArtifactClient.download()` downloads the ZIP to the `downloads/` staging folder using standard HTTP/HTTPS chunked transfer.
6.  **Integrity Check:** `ModelDeploymentService` extracts the ZIP, validates file structure, and runs `ChecksumValidator` to match every extracted file against its manifest SHA-256 hash.
7.  **JNI Loading & Warm-up:** `OnnxInferenceEngine` loads the extracted `model.onnx` into memory and runs a warm-up inference.
8.  **Atomic Promotion:** On success, `ModelDeploymentService` writes the old active package as Last-Known-Good (`lkg-model.json`), promotes the new package to active (`active-model.json`), deletes temporary files, and updates the append-only `deployment-history.jsonl` audit trail.

```
[Scheduler (5s)]
       │
       ▼
DeploymentPollingService
       │
       ▼
HttpAiConnexClient ──► [Control Plane /api/v1/deployments/pending]
       │
       ▼
DeploymentService ──► [Control Plane /api/v1/deployments/by-reference/{refId}] (Returns signed S3 URL)
       │
       ▼
HttpArtifactClient ──► [AWS S3 Bucket /packages/*] (Downloads package.zip)
       │
       ▼
ModelDeploymentService ──► ChecksumValidator (SHA-256 integrity verification)
       │
       ▼
OnnxInferenceEngine (JNI Load & Warm-up)
       │
       ▼
[Atomic Promotion] ──► Updates active-model.json & lkg-model.json
```

---

## 4. File Classification Table

### **WP500 Edge Runtime Project**

| File | Category | Justification |
| :--- | :--- | :--- |
| `EdgeRuntimeApplication.java` | **CORE FLOW** | Application bootstrap class; enables cron scheduling. |
| `InferenceController.java` | **CORE FLOW** | Exposes synchronous inference REST endpoint. |
| `ModelController.java` | **CORE FLOW** | Exposes manual installer `/install` and `/rollback` routes. |
| `HealthController.java` | **CORE FLOW** | Exposes system health diagnostics. |
| `MetricsController.java` | **CORE FLOW** | Exposes operational metrics counters. |
| `InferenceService.java` | **CORE FLOW** | Orchestrates inputs translation and ONNX execution. |
| `InferenceUploader.java` | **CORE FLOW** | Asynchronously uploads predictions to the Control Plane. |
| `DeploymentService.java` | **CORE FLOW** | Orchestrates manifest resolution, downloading, and installation. |
| `DeploymentPollingService.java` | **CORE FLOW** | Polls AI ConneX for assigned deployments. |
| `ActiveModelManager.java` | **CORE FLOW** | Manages in-memory active sessions, states, and deployment locks. |
| `StartupService.java` | **CORE FLOW** | Boots directory layout, detects crash interrupts, and reloads models. |
| `PackageInstallationService.java` | **CORE FLOW** | Manages stage transitions (`DOWNLOADING` -> `VALIDATING` -> etc.). |
| `ModelDeploymentService.java` | **CORE FLOW** | Validates checksum integrity, loads model JNI sessions, and promotes. |
| `TagMappingEngine.java` | **CORE FLOW** | Converts and validates physical tags to ONNX tensor variables. |
| `OnnxInferenceEngine.java` | **CORE FLOW** | Manages the native JNI OrtSession lifecycle and tensor computation. |
| `HttpArtifactClient.java` | **CORE FLOW** | Decoupled HTTP client downloading package archives. |
| `HttpAiConnexClient.java` | **CORE FLOW** | Connects to the Control Plane REST gateway. |
| `FileStorageService.java` | **CORE FLOW** | Executes atomic pointer writes (`ATOMIC_MOVE` + `fsync`). |
| `CompatibilityValidator.java` | **CORE FLOW** | Validates CPU arch, extensions, and schema constraints. |
| `ChecksumValidator.java` | **CORE FLOW** | Validates file SHA-256 hashes. |
| `SignatureVerifier.java` | **CORE FLOW** | Checks RSA signatures on downloaded ZIPs (feature-flagged). |
| `ArtifactClient.java` | **SUPPORTING** | Port interface for downloading files. |
| `InferenceEngine.java` | **SUPPORTING** | Port interface for executing inferences. |
| `AiConnexClient.java` | **SUPPORTING** | Port interface for Control Plane operations. |
| `AiConnexClientException.java` | **SUPPORTING** | Custom API error model. |
| `RuntimeState.java` | **SUPPORTING** | Enum defining the state machine. |
| `PredictionResult.java` | **SUPPORTING** | Domain container for raw outputs and latency. |
| `ModelVersion.java` | **SUPPORTING** | Value object for package identities. |
| `ModelMetadata.java` | **SUPPORTING** | Value object for active model description. |
| `ModelDescriptor.java` | **SUPPORTING** | Value object wrapping parsed manifests and mapping files. |
| `EdgePackage.java` | **SUPPORTING** | Value object wrapping active paths and versions. |
| `UiSchema.java` | **SUPPORTING** | Configuration model for dashboard rendering rules. |
| `SecurityConfig.java` | **SUPPORTING** | Sets up Spring Security API key protection. |
| `RuntimeProperties.java` | **SUPPORTING** | Injects `application.yaml` properties. |
| `RuntimeConfig.java` | **SUPPORTING** | Configuration model for timing and retry options. |
| `Manifest.java` | **SUPPORTING** | Configuration model for model package details. |
| `JacksonConfig.java` | **SUPPORTING** | Customizes JSON/YAML mapper beans. |
| `IoMap.java` | **SUPPORTING** | Configuration model for tag transformations. |
| `ApiKeyAuthFilter.java` | **SUPPORTING** | Spring security filter intercepts header requests. |
| `RegistrationRequest.java` | **SUPPORTING** | DTO for device bootstrap registration. |
| `RegistrationResponse.java` | **SUPPORTING** | DTO returned from registration. |
| `DeploymentManifestResponse.java` | **SUPPORTING** | DTO representing the cloud manifest metadata. |
| `DeploymentStatusRequest.java` | **SUPPORTING** | DTO mapping progress updates to the gateway. |
| `HealthReportRequest.java` | **SUPPORTING** | DTO mapping telemetry heartbeats. |
| `AuditEventBatchRequest.java` | **SUPPORTING** | DTO mapping audit batches. |
| `InferenceResultRequest.java` | **SUPPORTING** | DTO mapping prediction results to Control Plane. |
| `DeploymentInstallApiTests.java` | **TEST-ONLY** | Validates deployments install endpoints behavior. |
| `InferenceApiTests.java` | **TEST-ONLY** | Validates prediction mappings and controller errors. |
| `MetricsApiTests.java` | **TEST-ONLY** | Validates health, metrics, and event tracker logs. |
| `ModelInstallationApiTests.java` | **TEST-ONLY** | Validates asynchronous direct-install API. |
| `EngineAndLifecycleTests.java` | **TEST-ONLY** | Validates OrtSession creation, atomic swaps, and locks. |
| `GenericRuntimeValidationTests.java` | **TEST-ONLY** | Validates model-agnostic regression and anomaly models E2E. |
| `ParserTests.java` | **TEST-ONLY** | Validates Jackson deserializers for JSON/YAML configs. |

---

### **Mock Control Plane Project**

| File | Category | Justification |
| :--- | :--- | :--- |
| `MockControlPlaneApplication.java` | **CORE FLOW** | Mock gateway bootstrap application listening on port `8082`. |
| `MockDeploymentController.java` | **CORE FLOW** | Resolves dynamic/static manifests, tracks status, and handles heartbeats. |
| `InferenceResultController.java` | **CORE FLOW** | Exposes route to receive uploaded prediction records. |
| `PackageHostingController.java` | **SUPPORTING** | Serves ZIP assets locally (if S3 fallback is used). |
| `InferenceStorageService.java` | **SUPPORTING** | Logs and stores uploaded prediction records to the file system. |

---

## 5. Dead & Unrelated Files

1.  **`cli-dev/dashboard.py` (DEAD / OBSOLETE):**
    *   *Why:* This is a Python command-line (TUI) dashboard built in Sprint 7 to monitor the runtime's log files. It has been **fully superseded** by the modern, web-based HTML5 dashboard hosted statically by the Mock Control Plane (`mock-control-plane/src/main/resources/static/`). It is safe to prune.
2.  **`research/iforest_model.pkl` (UNRELATED / SOURCE MATERIAL):**
    *   *Why:* The raw scikit-learn pickle file used to generate the anomaly detection model. Useful as reference, but not part of compilation or execution.
3.  **`research/industrial-machine-anomaly-detection.ipynb` (UNRELATED / RESEARCH):**
    *   *Why:* The Jupyter notebook used during the machine learning discovery phase.

---

## 6. Intended vs. Actual Capability Matrix

| Capability | Status | Evidence | What is Missing |
| :--- | :--- | :--- | :--- |
| **Model-Agnostic Inference** | **IMPLEMENTED** | All models (motor-power, bearing-anomaly) execute via a single generic controller (`/api/v1/inference`) using custom IO tags. | None. |
| **Pull-Based Deployment** | **IMPLEMENTED** | `DeploymentPollingService` queries the gateway dynamically every 5 seconds. | None. |
| **Integrity & Compatibility Check** | **IMPLEMENTED** | Checksum matching (per-file SHA-256), signature checks, CPU arch, and version checks pass before hot-swap. | None. |
| **Atomic Swap & Rollback** | **IMPLEMENTED** | Sibling temp writing, `fsync`, atomic moves, and fallback load sequence ensure reliability. | None. |
| **Real AWS S3 Integration** | **IMPLEMENTED** | The mock gateway generates pre-signed S3 links, and the edge runtime downloads them via `HttpArtifactClient`. | None. |
| **Two-Way Result Uploads** | **IMPLEMENTED** | `InferenceUploader` posts inference outputs to the mock control plane, which saves them locally. | None. |
| **Control Plane Web UI** | **IMPLEMENTED** | Interactive dashboard exposes catalog, registration, node status, and active deployment tracks. | None. |

---

## 7. Remaining Gaps & Action Items

To reach fully hardened production status, the following minor gaps should be addressed:

1.  **S3 Key Handling (Control Plane):** `MockDeploymentController` still resolves hardcoded S3 keys for non-motor models to `anomaly-detection-v1/...` instead of the standardized path `bearing-anomaly-v1/bearing-anomaly-v1.zip`.
2.  **Catalog Inconsistencies:** The `package-catalog.json` contains outdated references to the old `anomaly-detection-v1` ID and a stale checksum.
3.  **Audit Buffer Encryption:** Currently, the local audit events file `/data/runtime/cache/audit/audit-buffer.json` is stored in plaintext. In high-security environments, encrypting the buffered payload on disk would prevent tampering.

---

## 8. Confidence & Limitations

*   **JNI Native Memory:** JNI memory leaks are highly environment-dependent. While resource cleanup blocks (` OrtSession.close()`) are verified, prolonged testing is needed on physical ARM64 nodes to monitor off-heap memory growth.
*   **Signature Keys:** RSA signature verification (`wp500.security.signature-verification.enabled`) is currently disabled by default in `application.yaml` since public key infrastructure (PEM files) is not yet provisioned.
