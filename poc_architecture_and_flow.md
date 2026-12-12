# WP500 Edge AI Deployment & Inference PoC
## Complete System Architecture & Data Flow

This document details the complete end-to-end Proof of Concept (PoC) pipeline that connects a physical industrial edge gateway (**WP500**) to a central control plane (**AI ConneX**) and a cloud storage backend (**AWS S3**). 

---

## 1. System Architecture Diagram

This diagram shows how the components interact across boundaries:

```mermaid
graph TD
    subgraph "Laptop / Control Station (Local Network)"
        Browser["Control Plane Dashboard (Browser)"]
        CP["Mock Control Plane (AI ConneX) <br/> Port 8082"]
    end

    subgraph "WP500 Edge Gateway (Device Network)"
        Edge["WP500 Edge Runtime <br/> Port 8081"]
        JNI["ONNX Native JNI Engine <br/> (C++ Memory)"]
        Disk["Local Partition <br/> /data/runtime/"]
    end

    subgraph "AWS Cloud"
        S3["AWS S3 Bucket <br/> (iconnex-edge-packages-akshay)"]
    end

    %% Model Deployment Path
    CP -- 1. Resolve Presigned URL --> S3
    Edge -- 2. Poll & Get URL --> CP
    Edge -- 3. Download ZIP --> S3
    Edge -- 4. Extract to Disk --> Disk
    Edge -- 5. Load Native Memory --> JNI

    %% Inference Path
    Browser -- 6. HTTP POST Inference Request --> Edge
    Edge -- 7. Maps Inputs & Executes --> JNI
    Edge -- 8. Return Response Immediately --> Browser

    %% Write-back Path
    Edge -- 9. Async Handoff (Background Daemon) --> CP
    CP -- 10. Archive Telemetry JSON --> S3
```

---

## 2. End-to-End Data Flow

The lifecycle of the system is divided into four distinct phases:

### Phase 1: Startup & Device Registration
1. The **WP500 Edge Runtime** boots up. 
2. It checks if it has a saved identity file at `/data/runtime/device-id.json`.
3. If not, it calls the Control Plane (`POST /api/v1/runtime/register`) passing its hardware details.
4. The Control Plane registers it, issues a unique ID (e.g. `EDGE-047023F7`), and the runtime saves this locally to disk. The state transitions to `IDLE`.

### Phase 2: Manifest Resolution & Model Deployment
1. Every 5 seconds, a scheduler in the Edge Runtime polls the Control Plane (`GET /api/v1/deployments/pending`).
2. When a deployment (e.g. `DEPLOY-001`) is triggered, the Control Plane requests a secure, temporary **presigned download URL** from **AWS S3** and returns it in the deployment manifest.
3. The Edge Runtime transitions to `DOWNLOADING` and downloads the package ZIP file directly from the S3 bucket to `/data/runtime/downloads/`.
4. It transitions to `VALIDATING`, checks the SHA-256 hash of the ZIP against the manifest, and executes security checks (like Zip Slip folder-escape prevention).
5. It transitions to `EXTRACTING`, unzipping the files into `/data/runtime/packages/package-<uuid>/`.
6. It transitions to `DEPLOYING` -> `LOADING`. The JNI engine reads `/data/runtime/packages/package-<uuid>/model.onnx` and loads it native-side.
7. It runs a single **warm-up inference** to guarantee the model is functional. Once verified, the pointer is atomically updated, and the runtime transitions to `ACTIVE`.

### Phase 3: Hot-Path Real-Time Inference
1. A client (or local PLC script) sends sensor metrics to the Edge Runtime:
   `POST http://192.168.1.240:8081/api/v1/inference`
2. The runtime's **`TagMappingEngine`** intercepts the request. It reads the active `io-map.json` contract to filter out unnecessary inputs and map PLC register keys (like `Test_Reg_1`) to the model's expected feature names (like `Ambient_Temp`).
3. The mapped float array is handed over the JNI boundary to the native ONNX runtime.
4. Native execution completes in **~30-40ms**.
5. The Edge Runtime returns the predictions and execution latency back to the caller **immediately** to ensure there is zero delay in local operations.

### Phase 4: Non-Blocking Telemetry Write-back
1. Instantly after returning the response, the Edge Runtime hands the inference inputs, outputs, and metadata over to a **background daemon thread pool**.
2. This background thread asynchronously pushes the result back to the Control Plane:
   `POST http://192.168.1.177:8082/api/v1/inference-results`
3. If the Control Plane is offline or slow, the Edge Runtime retries up to 2 times, but **never blocks** the main inference thread.
4. When the Control Plane receives the payload, it structures a JSON file under a partitioned directory path:
   `inference-data/<device-id>/<yyyy>/<mm>/<timestamp>-<uuid>.json`
5. It uploads this file to the **AWS S3** bucket. If AWS is unreachable or credentials are not configured, it safely writes it locally to `/mock-s3/` on the laptop.

---

## 3. Sequence Diagram

This sequence diagram details the exact order of calls and execution context for every component:

```mermaid
sequenceDiagram
    autonumber
    actor User as Laptop Browser / PLC
    participant Edge as WP500 Edge Runtime (Port 8081)
    participant CP as Mock Control Plane (Port 8082)
    participant S3 as AWS S3 / Cloud Storage

    %% Phase 1
    rect rgb(240, 248, 255)
        Note over Edge, CP: Phase 1: Startup & Registration
        Edge->>CP: POST /api/v1/runtime/register
        CP-->>Edge: Return edgeRuntimeId (EDGE-047023F7)
        Note over Edge: Saves identity to device-id.json
    end

    %% Phase 2
    rect rgb(245, 245, 245)
        Note over Edge, CP: Phase 2: Model Deployment (Polling)
        Edge->>CP: GET /api/v1/deployments/pending (Polls every 5s)
        CP-->>Edge: Returns Deployment Manifest (with S3 ZIP Link)
        Edge->>S3: GET /motor-power-v1.zip (Download package)
        S3-->>Edge: Returns model ZIP file
        Note over Edge: 1. Validates SHA-256 Checksum<br/>2. Extracts to /data/runtime/packages/<br/>3. Loads model.onnx to C++ Native Memory<br/>4. Runs warm-up inference
    end

    %% Phase 3
    rect rgb(255, 240, 245)
        Note over User, Edge: Phase 3: Real-Time Inference (Sync)
        User->>Edge: POST /api/v1/inference (JSON PLC registers)
        Note over Edge: TagMappingEngine maps registers to features
        Edge->>Edge: JNI Native C++ ONNX execution (~35ms)
        Edge-->>User: Returns Predictions & Latency (Immediately)
    end

    %% Phase 4
    rect rgb(240, 255, 240)
        Note over Edge, S3: Phase 4: Async Write-Back & Storage (Non-blocking)
        Note over Edge: Hands payload to Background Thread Pool
        Edge->>CP: POST /api/v1/inference-results (Async payload)
        alt AWS S3 Accessible
            CP->>S3: Uploads JSON to S3 bucket (under inference-data/device/yyyy/mm/)
        else S3 Offline Fallback
            CP->>CP: Saves locally to mock-s3/ folder
        end
    end
```

---

## 4. Operational & Memory Optimization Blueprint

Because the WP500 is an embedded industrial device, standard Java configurations will crash it. The following three optimizations are applied:

### A. Redirection of Temporary Directories (`-Djava.io.tmpdir`)
* **The Problem:** The ONNX JNI library extracts its heavy native libraries (`.so` files) into the default `/tmp` directory on startup. On the WP500, `/tmp` is a **RAM-based file system (tmpfs)**. Leaked libraries eventually fill it up to 100%, choking the OS and crashing the JVM.
* **The Solution:** We direct the JVM to use a persistent folder on the physical disk partition (`/data`) for temporary files:
  `-Djava.io.tmpdir=/data/runtime/tmp`

### B. JVM Heap Constraint (`-Xms` / `-Xmx`)
* **The Problem:** ONNX Runtime allocates large chunk arrays in **native C++ memory** (off-heap). If the Java Heap is allowed to grow too large (e.g. `512MB`), the combined usage of Java RAM + Native C++ RAM + OS processes exceeds the physical hardware limits, triggering the **Linux OOM (Out of Memory) Killer** to force-terminate the application.
* **The Solution:** Constrain the Java heap so there is plenty of breathing room for the native JNI layer:
  `-Xms64m -Xmx256m`

### C. Low-Memory JNI Settings
* In [OnnxInferenceEngine.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/OnnxInferenceEngine.java), the ONNX session options are tuned to avoid memory arenas and thread spawns:
  * `SEQUENTIAL` execution mode is enforced.
  * Internal threads are capped to `1`.
  * CPU memory arena allocator caching is disabled (`session.enable_cpu_mem_arena=0`).
  * Safety gate threshold (`minimum-free-memory-mb`) is lowered to `50` so starting with a small heap doesn't trip safety limits.
