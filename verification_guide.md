# WP500 Edge Runtime - Phase 3 E2E Verification & Demonstration Guide

This guide details the complete step-by-step process to compile, deploy, and verify the integrated **WP500 Edge Runtime** and **Mock AI ConneX Control Plane** in a physical multi-machine environment.

---

## Network Architecture

The mock control plane runs on the laptop PC, and the edge runtime runs on the physical WP500 device. Package ZIPs are hosted in AWS S3 (Option B) and resolved dynamically via the mock registry.

```
+----------------------------------------+              +------------------------------------------+
|               Laptop PC                |              |               WP500 Device               |
|                                        |              |                                          |
|  +----------------------------------+  |  HTTP Calls  |  +------------------------------------+  |
|  | Mock AI ConneX Server (Port 8082)|◄─┼──────────────┼──┤ Spring Boot Edge Runtime (Port 8081)│  |
|  +------------------┬---------------+  |              |  +----------------─┬──────────────────+  |
|                     │                  |              |                    │ (JNI)               |
|                     │                  |              |                    v                     |
|                     │                  |              |  +----------------────────────────----+  |
|                     │                  |              |  | ONNX Inference Engine              |  |
|                     │                  |              |  +----------------─▲──────────────────+  |
|                     │                  |              |                    │                     |
|                     │                  |              +────────────────────┼─────────────────────+
|                     │                  |                                   │
|                     │                  |           Downloads Package ZIP   │
|                     └──────────────────┼───────────────────────────────────┘
|                                        |
+----------------------------------------+
```

---

## Prerequisites & Configuration

Before starting, obtain your laptop's local IPv4 address (e.g. `192.168.1.50`).
- Open a Command Prompt on your laptop and run `ipconfig`.
- Find your local IPv4 address under your active network adapter.
- In this guide, replace `<LAPTOP_IP>` with your actual laptop IP.

---

## Phase 1: Compile & Start the Mock Control Plane (On Laptop)

The mock control plane resolves deployment manifest files, handles device registration, tracks deployment status updates, and accepts healthheartbeats.

1. Open a PowerShell/cmd window on your laptop.
2. Navigate to the mock control plane workspace:
   ```powershell
   cd x:\TAS\onxx\mock-control-plane
   ```
3. Compile and launch the mock control plane (which binds to port `8082` by default):
   ```powershell
   mvn spring-boot:run
   ```
   *Verify in the output:* `Tomcat started on port 8082` and `Started MockControlPlaneApplication`.

---

## Phase 2: Compile & Deploy the Edge Runtime (Laptop to WP500)

1. Open a second PowerShell/cmd window on your laptop.
2. Navigate to the edge runtime workspace and compile the production fat JAR:
   ```powershell
   cd x:\TAS\onxx\wp500-edge-runtime
   mvn clean package -DskipTests
   ```
   *Output file:* `x:\TAS\onxx\wp500-edge-runtime\target\wp500-edge-runtime-1.0.0.jar`
3. Launch WinSCP (or any SFTP client) and connect to the WP500 device at `192.168.1.76` using your superuser credentials.
4. Upload `wp500-edge-runtime-1.0.0.jar` to the home directory on the device:
   - **Local Path:** `x:\TAS\onxx\wp500-edge-runtime\target\wp500-edge-runtime-1.0.0.jar`
   - **Remote Path:** `/home/super/wp500-edge-runtime-1.0.0.jar`

---

## Phase 3: Execution & E2E Verification (On WP500 via SSH)

Open **two separate PuTTY SSH windows** connected to the WP500 (`192.168.1.76`).

### PuTTY Window 1: Server Console
Start the Edge Runtime JAR, binding it to port **`8081`** (avoiding pre-existing Tomcat port conflicts) and telling it to communicate with the mock control plane running on your laptop:

```bash
cd /home/super
/data/jre21/jdk-21.0.10-lite/bin/java \
  -Dserver.port=8081 \
  -Dwp500.ai-connex.base-url=http://<LAPTOP_IP>:8082 \
  -jar wp500-edge-runtime-1.0.0.jar
```
*Keep this window open.* Verify:
- The server boots successfully on port `8081`.
- The background registration task succeeds: `[REGISTRATION] Loaded existing identity from disk. edgeRuntimeId=EDGE-...`.
- The background health heartbeat scheduler initializes.

---

### PuTTY Window 2: Test Console

Use this console to trigger deployment operations and run test predictions.

#### 1. Verify Initial Health
Query the runtime health endpoint:
```bash
curl -i http://localhost:8081/api/v1/health
```
**Expected Response (HTTP 200):**
```json
{
  "status": "UP",
  "runtimeState": "ACTIVE",
  "activeModelVersion": null
}
```

#### 2. Trigger Model Installation
Submit a POST request to install the model using the AI ConneX reference ID (`DEPLOY-001`):
```bash
curl -i -X POST -H "Content-Type: application/json" \
  -d '{"deploymentRefId": "DEPLOY-001"}' \
  http://localhost:8081/api/v1/deployments/install
```
**Expected Response (HTTP 202):**
```text
HTTP/1.1 202 Accepted
```

#### 3. Monitor the Server Log (In PuTTY Window 1)
Verify that the following stages execute successfully in order:
1. **Resolve**: Runtime requests `GET /api/v1/deployments/by-reference/DEPLOY-001` from the laptop mock control plane. The mock plane dynamically rewrites the package download URL and returns a simulated signed URL.
2. **Verify URL Expiry**: Runtime parses `expiresAt` and verifies the URL has not expired.
3. **Download**: Runtime downloads the ZIP over the LAN from S3.
4. **Integrity Validation**: Computes download SHA-256 and matches against the static checksum `35a3fb93...`.
5. **Extract & Load**: Extracts package files, loads the JNI session, and runs a warm-up inference: `Warm-up inference succeeded`.
6. **Activate**: Writes pointer `active-pointer.json` atomically and changes state: `VALIDATING → ACTIVE`.
7. **Report Status**: Dispatches status `ACTIVE` back to the mock control plane.

#### 4. Query the Active Model Details
Verify the active model status:
```bash
curl -i http://localhost:8081/api/v1/models/current
```
**Expected Response (HTTP 200):**
```json
{
  "packageId": "motor-power-v1",
  "version": "1.0.0",
  "modelFile": "motor_power_model.onnx",
  "runtimeState": "ACTIVE",
  "loaded": true
}
```

#### 5. Verify Mock Status Storage
Check if the mock control plane correctly registered the deployment status. Run this from a powershell on your laptop or curl on the WP500:
```bash
curl -i http://<LAPTOP_IP>:8082/api/v1/internal/deployments/status
```
**Expected Response (HTTP 200):**
```json
{
  "DEPLOY-001": "ACTIVE"
}
```

#### 6. Execute Test Inference
Run a prediction request passing physical PLC telemetry tags as keys:
```bash
curl -i -X POST -H "Content-Type: application/json" \
  -d '{"inputs": {
    "PLC.MOTOR01.AMBIENT_TEMP": 25.0, 
    "PLC.MOTOR01.TEMP": 60.0, 
    "PLC.MOTOR01.RPM": 1500.0, 
    "PLC.MOTOR01.VOLTAGE": 415.0, 
    "PLC.MOTOR01.CURRENT": 10.0, 
    "PLC.MOTOR01.LOAD": 75.0
  }}' \
  http://localhost:8081/api/v1/inference
```
**Expected Response (HTTP 200):**
```json
{
  "outputs": {
    "PLC.MOTOR01.PREDICTED_POWER": 16.255486
  },
  "latencyMs": 34,
  "modelVersion": "1.0.0"
}
```

---

## Troubleshooting & Staging Tips

### 1. nftables Port 8081 Block
If you cannot hit the WP500 REST API from your laptop (e.g. timeout on Postman), configure a firewall exception rule in `nftables` on the WP500:
```bash
sudo nft insert rule inet firewall inbound_lan0 tcp dport 8081 accept comment "wp500 edge runtime"
```

### 2. AWS S3 DNS Resolution failure
If the package download fails with `java.nio.channels.UnresolvedAddressException`, update the device's nameserver settings temporarily to Google DNS:
```bash
echo "nameserver 8.8.8.8" | sudo tee /etc/resolv.conf
```

### 3. Disk Space Optimization
Ensure you run the edge runtime with the workspace redirected to the `/data` mount point (`/data/runtime`) to prevent filling the small root partition `/`:
```bash
# This is handled automatically by the default workspace-root config in application.yaml,
# but can be explicitly overridden via CLI arguments if needed:
--wp500.runtime.workspace-root=/data/runtime
```
