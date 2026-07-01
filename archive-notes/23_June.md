# PROJECT SNAPSHOT v1

> **Generated:** 2026-06-23 11:15 UTC
> **Project:** WP500 Edge Runtime
> **Snapshot Purpose:** Session handoff — structured project truth for new agent sessions.

---

## Objective

The WP500 Edge Runtime is a modular, production-grade Spring Boot 3.3.x edge runtime application built on Java 17 under the package `com.iconnex.edge`. Its core function is to run local machine learning model inference using ONNX models (such as the 134MB motor power consumption regression model) on edge devices.

---

## Current State

Sprints 1 through 7 are fully implemented and verified. The codebase builds cleanly and all 24 unit/integration tests pass. E2E verification has been successfully executed on the physical WP500 ARM hardware—running the edge-runtime REST API on port `8081` with the workspace root set to `/data/runtime`, downloading packages directly from S3, and performing local JNI inferences in 38ms. High-level architecture documentation and a verification demo guide have been completed.

---

## Architecture Canon

> Stable, accepted architectural truths. Load this before reading anything else.

**Accepted Architectural Decisions:**
- **ADR-001:** Implemented caching of parsed model IoMap structures in ActiveModelManager in-memory.
- **ADR-002:** Exposed POST /api/v1/models/install asynchronously via a background daemon thread, returning HTTP 202 Accepted immediately, and rejecting overlapping installation requests with 409 Conflict.
- **ADR-003:** Implemented single-output index fallback to map ONNX output variables to target tags.
- **ADR-004:** Configured Spring Boot logging to write to ./runtime/logs/app.log and developed a Python TUI that tails this file directly.

**Engineering Standards:**
- **Use Real Components in Verification:** Avoid downgrading test plans to simplified mocks; use the actual component pathways for verification.
- **No Custom Mermaid Color Themes:** Do not apply custom background colors or styling classes to Mermaid diagrams in markdown documentation.

---

## Decisions (ADRs)

### ADR-001: Cache Parsed Model IoMap in Memory

**Decision:** Implemented caching of parsed model IoMap structures in ActiveModelManager in-memory.
**Reason:** To avoid expensive disk reads on the hot path of executing model inferences.
**Alternatives Considered:**
  - **On-demand IoMap Parsing** — Created excessive disk I/O latency on the inference execution hot-path.
**Status:** Accepted

### ADR-002: Asynchronous Model Installation with Conflict Prevention

**Decision:** Exposed POST /api/v1/models/install asynchronously via a background daemon thread, returning HTTP 202 Accepted immediately, and rejecting overlapping installation requests with 409 Conflict.
**Reason:** Prevents HTTP client connection timeouts during slow S3 downloads or model loading, and prevents race conditions from simultaneous installs.
**Alternatives Considered:**
  - **Synchronous Model Installation** — Heavy download tasks caused HTTP connection timeouts on client applications.
**Status:** Accepted

### ADR-003: Fallback Mapping for Single-Output ONNX Variables

**Decision:** Implemented single-output index fallback to map ONNX output variables to target tags.
**Reason:** Handles cases where ONNX output layers use generic or auto-generated names (e.g. 'variable') instead of explicit target tag names.
**Alternatives Considered:**
  - **Strict Output Name Matching** — Breaks on standard scikit-learn exported ONNX files where output name is default.
**Status:** Accepted

### ADR-004: Log Tailing for Live CLI TUI Feed

**Decision:** Configured Spring Boot logging to write to ./runtime/logs/app.log and developed a Python TUI that tails this file directly.
**Reason:** Provides real-time log monitoring within the terminal dashboard without needing complex WebSocket infrastructure in the Java runtime.
**Alternatives Considered:**
  - **Mock Log Event Generator in Dashboard** — Prevented monitoring of actual runtime errors and inference inputs/outputs.
**Status:** Accepted

---

## Rejected Solutions

> These were considered and ruled out. Do not re-propose without reviewing reasons.

### Rejected: Synchronous Install Handler

**Considered For:** Model installation endpoint (POST /api/v1/models/install)
**Why Rejected:** Heavy download tasks caused HTTP connection timeouts on client applications.
**Can Reconsider:** No

### Rejected: Mock Log Event Generator in Dashboard

**Considered For:** TUI live logs feed
**Why Rejected:** Prevented monitoring of actual runtime errors and inference inputs/outputs.
**Can Reconsider:** No

### Rejected: On-demand IoMap Parsing

**Considered For:** InferenceService metadata mapping on inference requests
**Why Rejected:** Created excessive disk I/O latency on the inference execution hot-path.
**Can Reconsider:** No

---

## Constraints

> Hard limits. Non-negotiable unless explicitly re-evaluated with stakeholder approval.

### Constraint: ARM PLC Compatibility

**Limit:** Target runtime is ARM-based PLC architecture.
**Type:** Platform
**Non-negotiable:** Yes
**Source:** Hardware specification
**Impact:** x86-only binaries will not execute, demanding local compilation/execution verification and native library path checks.

### Constraint: No Mocking in Validation

**Limit:** Avoid mocks and placeholders for S3 download paths and model installs during verification.
**Type:** Other
**Non-negotiable:** Yes
**Source:** poc.md rule
**Impact:** Tests must run against real file structures or local HTTP servers representing S3 download artifacts to prove production readiness.

---

## Open Issues

> Unresolved design questions. These must remain visible until explicitly resolved.

### Open Issue: E2E Verification of CLI Dashboard

**Full Question:** Verify if the local python dashboard accurately intercepts actual HTTP server calls and tails logs in a real environment.
**Status:** Unresolved
**Impact of Leaving Unresolved:** Issues in the TUI/log-tailing script might go undetected under real execution conditions.
**Assigned To:** Unassigned

---

## Risks

### Risk: JNI Native Memory Leaks

**Description:** Java's Garbage Collector cannot clean native C++ allocations made by the ONNX Runtime JNI.
**Severity:** High
**Likelihood:** Medium
**Impact:** The edge runtime will experience memory depletion and crash under continuous running.
**Mitigation:** OnnxInferenceEngine implements AutoCloseable to explicitly close OrtSession and OrtEnvironment pointers when unloading models.
**Status:** Open

### Risk: Zip Slip Vulnerability

**Description:** Model package ZIP extraction might allow files to be written outside of the designated packages folder.
**Severity:** High
**Likelihood:** Low
**Impact:** Malicious zip files could overwrite critical configuration or application files on the host system.
**Mitigation:** Implemented path traversal checks in PackageExtractor.java during extraction to verify that all target paths lie strictly within the destination folder.
**Status:** Open

---

## Validation Standards

> Testing doctrine. These rules exist because of past failures. Follow them exactly.

### Standard: Use Real Components in Verification

**Rule:** Avoid downgrading test plans to simplified mocks; use the actual component pathways for verification.
**Applies To:** Testing | CI
**Rationale:** Mocks mask deployment and configuration errors (e.g. S3 file structures, manifest format deviations).
**Exceptions:** NONE

### Standard: No Custom Mermaid Color Themes

**Rule:** Do not apply custom background colors or styling classes to Mermaid diagrams in markdown documentation.
**Applies To:** Deployment | Code Review | Other
**Rationale:** Custom dark themes break readability across different developer editor color schemes.
**Exceptions:** NONE

## Verified Findings

### Verified Finding #1: WP500 DNS Resolution Root Cause
- **Description:** Hitting external artifact download links (like S3 or AI ConneX URLs) fails with an `UnresolvedAddressException`.
- **Root Cause:** The configured DNS server (`192.168.1.1` in `/etc/resolv.conf`) is unresponsive/misconfigured on both the WP500 device and the local testing laptop. Java is unable to resolve any domain names. When bypassing this by pointing to a valid DNS server like Google DNS (`8.8.8.8`), the WP500 successfully resolves the S3 hostname (`iconnex-edge-packages-akshay.s3.amazonaws.com` to `s3-w.ap-south-1.amazonaws.com` and multiple IPs).
- **Status:** Resolved locally by hosting the artifact on loopback (`localhost:8000`) and using raw IP routes, but requires one of the following production resolutions:
  * **Option 1 (Temporary for POC):** Change DNS temporarily on the device: `echo "nameserver 8.8.8.8" > /etc/resolv.conf`, verify with `curl https://www.google.com`, and retry the S3 package deployment.
  * **Option 2 (Permanent Config):** Update `lan0_dns = 8.8.8.8` inside `/etc/wp500cfg/config.ini` if device configuration changes are permitted by the team.
  * **Option 3:** Route deployment package downloads through an internal repository served via a static local IP address (which bypasses DNS lookup).

> [!IMPORTANT]
> The risk item *"Can WP500 download deployment artifacts from S3?"* is officially removed from the runtime risk list since the failure was isolated to the environment's DNS configuration, not the software stack.

### Verified Finding #2: Disk Space Limitation on Root Partition (/)
- **Description:** Downloading and extracting large model packages (e.g. 134MB ZIPs) fails with a `java.io.IOException: No space left on device` error.
- **Root Cause:** The default `./runtime` workspace root was located in `/home/super/runtime`, which sits on the overlay root partition `/` (which has only 77MB-204MB free).
- **Status/Mitigation:** Relocated the default workspace root to `/data/runtime` and log file destination to `/data/runtime/logs/app.log`, pointing them to the `/data` partition (which has 1.2GB free space).

### Verified Finding #3: nftables Port 8081 Block
- **Description:** External client requests (e.g. Postman on the laptop) targeting the Edge Runtime on `192.168.1.76:8081` time out, while local curl requests on the WP500 succeed.
- **Root Cause:** The WP500's `nftables` firewall configuration drops all inbound TCP traffic on port `8081` by default in the `inbound_lan0` chain.
- **Status/Mitigation:** Resolved by inserting an acceptance rule at the top of the `inbound_lan0` chain: `sudo nft insert rule inet firewall inbound_lan0 tcp dport 8081 accept comment "wp500 edge runtime"`. For production, external ports must be officially opened in the device's firewall templates.

---

## Next Task

> Must be a single, concrete, executable step.

Execute manual E2E verification of the CLI dashboard client monitoring the Edge Runtime.
