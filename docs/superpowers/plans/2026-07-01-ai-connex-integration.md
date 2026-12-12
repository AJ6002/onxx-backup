# Phase 3 — AI ConneX Control Plane Integration Plan

This plan details the verification, audit, and refinement of the integration between the **WP500 Edge Runtime** (Execution Plane) and the **Mock AI ConneX Server** (Control Plane).

Since the foundation classes for Phase 3 are already present in the codebase, this phase focuses on auditing the implementation for robust error handling, verifying E2E communication, and ensuring all mock endpoints behave predictably under normal and failure modes.

---

## Architecture Flow

```text
WP500 Edge Runtime (Port 8081)             Mock AI ConneX Server (Port 8082)
       │                                                   │
       │─── 1. POST /api/v1/runtime/register ─────────────►│
       │◄── Returns: {edgeRuntimeId: "EDGE-xxxx"} ─────────│ (Identity Cached Locally)
       │                                                   │
       │─── 2. POST /api/v1/deployments/install ───────────│ (Triggered via API)
       │                                                   │
       │─── 3. GET /api/v1/deployments/by-ref/{refId} ────►│
       │◄── Returns: {downloadUrl: "...", checksum: "..."}─│ (Resolves deployment package)
       │                                                   │
       │─── 4. [Downloads, Extracts & Promotes Model] ─────│
       │                                                   │
       │─── 5. POST /api/v1/deployments/status (ACTIVE) ──►│
       │◄── Returns: {accepted: true} ─────────────────────│ (Deployment Status Logged)
       │                                                   │
       │─── 6. Periodic Health Heartbeats ────────────────►│
       │◄── Returns: {accepted: true} ─────────────────────│ (Telemetry Heartbeats)
       │                                                   │
       │─── 7. Asynchronous Audit Event Reports ──────────►│
       │◄── Returns: {accepted: true} ─────────────────────│ (Audit Logs Uploaded)
```

---

## User Review Required

> [!IMPORTANT]
> **Mock vs. Production Configuration:**
> * All calls route through `HttpAiConnexClient` targeting the configurable property `wp500.ai-connex.base-url`. 
> * The mock control plane server runs locally on port `8082` by default. 
> * For production, only the property `wp500.ai-connex.base-url` needs to be updated to point to the real AI ConneX cloud endpoint.

> [!WARNING]
> **Registration Resiliency:**
> * If the mock control plane is offline during startup, the Edge Runtime continues to boot and operates in `UNREGISTERED` state. It will retry registration on subsequent lifecycle events, ensuring local inference remains fully functional.

---

## Proposed Components for Audit & Verification

### 1. Control Plane Server (`mock-control-plane` project)
- **[MockDeploymentController.java](file:///x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/controller/MockDeploymentController.java)**
  Exposes REST endpoints for registration, status, heartbeats, and audit trails.
- **[PackageHostingController.java](file:///x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/controller/PackageHostingController.java)**
  Serves the static model package ZIP files (simulating an S3 bucket storage path).

### 2. Runtime Execution Plane (`wp500-edge-runtime` project)
- **[HttpAiConnexClient.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/HttpAiConnexClient.java)**
  Implements HTTP RestClient calls with header injections (Correlation IDs, Device IDs).
- **[RuntimeRegistrationService.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/RuntimeRegistrationService.java)**
  Coordinates initial registration and persists identity locally to `device-id.json`.
- **[DeploymentService.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/DeploymentService.java)**
  Coordinates downloading, validating, and activating model packages from AI ConneX.
- **[HealthReportingService.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/HealthReportingService.java)**
  Runs a background scheduler to send periodic JVM and OS telemetry heartbeats.
- **[AuditReportingService.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/AuditReportingService.java)**
  Batches and uploads local audit lifecycle logs asynchronously to the control plane.
- **[StartupService.java](file:///x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/StartupService.java)**
  Triggers registration check immediately on startup.

---

## Verification Plan

### 1. Automated Tests
- Audit and execute the registration and deployment unit tests:
  - `RuntimeRegistrationServiceTests`
  - `AuditReportingServiceTests`
  - `DeploymentServiceTests`
  ```bash
  mvn test -Dtest=RuntimeRegistrationServiceTests,AuditReportingServiceTests,DeploymentServiceTests
  ```

### 2. Manual E2E Flow Trace
- Boot both the `mock-control-plane` (on port 8082) and `wp500-edge-runtime` (on port 8081).
- Monitor logs to verify automatic registration on boot and heartbeat telemetry.
- Trigger a model deployment via REST: `/api/v1/deployments/install` with payload `DEPLOY-001`.
- Verify the active model switches and status changes are reported to the control plane.
