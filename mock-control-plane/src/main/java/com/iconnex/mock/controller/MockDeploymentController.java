package com.iconnex.mock.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mock implementation of the AI ConneX Control Plane REST API.
 *
 * <p>All endpoints log incoming payloads and return predefined success responses.
 * Failure simulation is available via the {@code ?simulate=error} / {@code ?simulate=404}
 * query parameters to exercise the WP500 runtime's resilience paths.
 *
 * <h3>Contract (draft v1):</h3>
 * <pre>
 *   POST  /api/v1/runtime/register                      — Device registration
 *   GET   /api/v1/deployments/by-reference/{refId}      — Manifest resolution
 *   POST  /api/v1/deployments/status                    — Deployment lifecycle event
 *   POST  /api/v1/runtime/health                        — Health heartbeat
 *   POST  /api/v1/audit/events                          — Audit event ingestion
 * </pre>
 *
 * <h3>Recommendations implemented:</h3>
 * <ul>
 *   <li>#1  — API treated as a draft contract; all payloads logged for inspection.</li>
 *   <li>#4  — API versioning: all paths are under {@code /api/v1/}.</li>
 *   <li>#10 — Concurrency: registry backed by {@link ConcurrentHashMap}.</li>
 *   <li>#11 — Failure simulation: use {@code ?simulate=error|404|timeout} to test resilience.</li>
 *   <li>#12 — Capability-based registration: request includes {@code capabilities} map.</li>
 *   <li>#15 — Correlation IDs: all responses include {@code requestId} + {@code edgeRuntimeId}.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1")
@Slf4j
public class MockDeploymentController {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final ConcurrentHashMap<String, Map<String, Object>> dynamicDeployments = new ConcurrentHashMap<>();
    private int deploymentCounter = 1;

    @Value("${aws.s3.bucket:iconnex-edge-packages-akshay}")
    private String s3Bucket;

    @Value("${aws.s3.region:ap-south-1}")
    private String s3Region;

    private S3Presigner s3Presigner;

    @PostConstruct
    public void initPresigner() {
        try {
            this.s3Presigner = S3Presigner.builder()
                    .region(Region.of(s3Region))
                    .build();
            log.info("[MOCK] Initialized AWS S3 Presigner for region: {} and bucket: {}", s3Region, s3Bucket);
        } catch (Exception e) {
            log.warn("[MOCK] Could not initialize AWS S3 Presigner (will fallback to local hosting if credentials missing): {}", e.getMessage());
        }
    }

    public String generatePresignedUrl(String key) {
        if (s3Presigner == null) {
            log.warn("[MOCK] S3Presigner not initialized. Falling back to local URL for key: {}", key);
            String filename = key.substring(key.lastIndexOf('/') + 1);
            return "http://localhost:8082/packages/" + filename;
        }
        try {
            GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                    .bucket(s3Bucket)
                    .key(key)
                    .build();

            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                    .signatureDuration(Duration.ofMinutes(15))
                    .getObjectRequest(getObjectRequest)
                    .build();

            PresignedGetObjectRequest presignedRequest = s3Presigner.presignGetObject(presignRequest);
            String url = presignedRequest.url().toString();
            log.info("[MOCK] Generated pre-signed S3 URL: {}", url);
            return url;
        } catch (Exception e) {
            log.error("[MOCK] Failed to generate pre-signed URL for key: {}, falling back to local URL", key, e);
            String filename = key.substring(key.lastIndexOf('/') + 1);
            return "http://localhost:8082/packages/" + filename;
        }
    }

    @GetMapping("/models")
    public ResponseEntity<org.springframework.core.io.Resource> getAvailableModels() {
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(new org.springframework.core.io.ClassPathResource("package-catalog.json"));
    }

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
                ? "5f455baeca787ba24080d8b5e5da16e753c7ce4c99142a55d61761322cd014ea"
                : "ebea22e1ac519cea6ddf32636fcdcbc182d97b63ccf270cc0e395b17c66edb1d";
        String s3Key = "motor-power-v1".equals(modelId) ? "motor-power-v1/motor-power-v1.zip" : "anomaly-detection-v1/anomaly-detection-v1.0.0.zip";

        String presignedUrl = generatePresignedUrl(s3Key);

        manifest.put("packageUrl", presignedUrl);
        manifest.put("checksum", checksum);

        Map<String, Object> artifact = new HashMap<>();
        artifact.put("url", presignedUrl);
        artifact.put("checksum", checksum);
        manifest.put("artifact", artifact);

        dynamicDeployments.put(refId, manifest);
        log.info("[MOCK] Created dynamic deployment: {} -> {}", refId, modelId);
        return ResponseEntity.ok(Map.of("deploymentRefId", refId));
    }

    /**
     * In-memory device registry: edgeRuntimeId → registration payload.
     * (Recommendation #10 — ConcurrentHashMap for thread-safety in mock).
     */
    private final ConcurrentHashMap<String, Map<String, Object>> registeredDevices = new ConcurrentHashMap<>();

    /**
     * In-memory deployment status log: deploymentRefId → last reported status.
     */
    private final ConcurrentHashMap<String, String> deploymentStatusLog = new ConcurrentHashMap<>();

    // ── POST /api/v1/runtime/register ──────────────────────────────────────────

    /**
     * Registers a WP500 edge runtime with the control plane.
     *
     * <p>Request body (all fields optional on mock):
     * <pre>{@code
     * {
     *   "deviceSerial": "WP500-SN-12345",
     *   "hardwareModel": "WP500",
     *   "arch": "aarch64",
     *   "osVersion": "Ubuntu 22.04",
     *   "javaVersion": "21",
     *   "onnxRuntimeVersion": "1.18.0",
     *   "runtimeVersion": "1.0.0",
     *   "capabilities": { "opset": 18, "memoryMb": 4096 }
     * }
     * }</pre>
     *
     * <p>Response:
     * <pre>{@code { "edgeRuntimeId": "EDGE-xxxx", "accepted": true, "requestId": "uuid" }}</pre>
     */
    @PostMapping("/runtime/register")
    public ResponseEntity<Map<String, Object>> registerRuntime(
            @RequestBody(required = false) Map<String, Object> request,
            @RequestParam(value = "simulate", required = false) String simulate) {

        // — Failure simulation (Recommendation #11)
        if ("error".equals(simulate)) {
            log.warn("[MOCK] Simulating 500 error on /runtime/register");
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Simulated internal error", "code", "MOCK_ERROR"));
        }

        String requestId    = UUID.randomUUID().toString();
        String edgeRuntimeId = "EDGE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        log.info("[MOCK][register] Registering new runtime. Serial={}, edgeRuntimeId={}, requestId={}",
                request != null ? request.get("deviceSerial") : "unknown",
                edgeRuntimeId, requestId);
        log.debug("[MOCK][register] Full payload: {}", request);

        // Persist in registry
        Map<String, Object> record = new HashMap<>();
        if (request != null) record.putAll(request);
        record.put("edgeRuntimeId", edgeRuntimeId);
        record.put("registeredAt", java.time.Instant.now().toString());
        registeredDevices.put(edgeRuntimeId, record);

        Map<String, Object> response = new HashMap<>();
        response.put("edgeRuntimeId", edgeRuntimeId);
        response.put("accepted", true);
        response.put("requestId", requestId);
        response.put("schemaVersion", "v1");

        return ResponseEntity.ok(response);
    }

    // ── GET /api/v1/deployments/by-reference/{deploymentRefId} ───────────────

    /**
     * Resolves a deployment reference ID to a downloadable manifest.
     *
     * <p>Reads from classpath {@code deployments/{deploymentRefId}.json}.
     * Returns {@code 404} if the reference is not registered.
     *
     * <p>Response body schema (Recommendation #5 — frozen manifest contract):
     * <pre>{@code
     * {
     *   "deploymentRefId": "DEPLOY-001",
     *   "packageId":       "motor-power-v1",
     *   "packageVersion":  "1.0.0",
     *   "modelVersion":    "1.0.0",
     *   "schemaVersion":   "v1",
     *   "downloadUrl":     "http://localhost:8082/packages/motor-power-v1.zip",
     *   "sha256":          "...",
     *   "expiresAt":       "2026-12-31T23:59:59Z",
     *   "runtimeCompatibility": { "minOnnxOpset": 12, "arch": "aarch64" }
     * }
     * }</pre>
     */
    @GetMapping({"/deployments/{deploymentRefId}", "/deployments/by-reference/{deploymentRefId}"})
    public ResponseEntity<Map<String, Object>> getDeploymentByReference(
            @PathVariable String deploymentRefId,
            @RequestParam(value = "simulate", required = false) String simulate,
            @RequestHeader(value = "X-Edge-Runtime-Id", required = false) String edgeRuntimeId,
            @RequestHeader(value = "X-Request-Id",      required = false) String requestId,
            HttpServletRequest request) {

        // — Failure simulations (Recommendation #11)
        if ("404".equals(simulate)) {
            log.warn("[MOCK] Simulating 404 for deployment reference: {}", deploymentRefId);
            return ResponseEntity.notFound().build();
        }
        if ("error".equals(simulate)) {
            log.warn("[MOCK] Simulating 500 error for deployment reference: {}", deploymentRefId);
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Simulated server error", "deploymentRefId", deploymentRefId));
        }

        // Production-aligned resolution sequence logs (Issue 6)
        log.info("[MOCK][manifest] Resolving deployment reference: {}", deploymentRefId);

        // Check dynamic deployments registry first
        if (dynamicDeployments.containsKey(deploymentRefId)) {
            log.info("[MOCK][manifest]   Found in dynamic deployments registry.");
            Map<String, Object> manifest = new HashMap<>(dynamicDeployments.get(deploymentRefId));

            String modelId = (String) manifest.get("modelId");
            String s3Key = "motor-power-v1".equals(modelId) ? "motor-power-v1/motor-power-v1.zip" : "anomaly-detection-v1/anomaly-detection-v1.0.0.zip";
            String presignedUrl = generatePresignedUrl(s3Key);

            manifest.put("packageUrl", presignedUrl);
            @SuppressWarnings("unchecked")
            Map<String, Object> artifact = (Map<String, Object>) manifest.get("artifact");
            if (artifact != null) {
                artifact.put("url", presignedUrl);
            }

            manifest.put("requestId",       requestId != null ? requestId : UUID.randomUUID().toString());
            manifest.put("edgeRuntimeId",   edgeRuntimeId != null ? edgeRuntimeId : "unknown");
            manifest.put("schemaVersion",   "v1");

            return ResponseEntity.ok(manifest);
        }

        log.info("[MOCK][manifest]   1. Lookup deploymentRefId='{}' in Deployment Registry...", deploymentRefId);

        // Load from classpath resources/deployments/{deploymentRefId}.json
        String resourcePath = "/deployments/" + deploymentRefId + ".json";
        try (InputStream stream = getClass().getResourceAsStream(resourcePath)) {
            if (stream == null) {
                log.warn("[MOCK][manifest] Deployment reference not found in registry: {}", deploymentRefId);
                return ResponseEntity.notFound().build();
            }
            log.info("[MOCK][manifest]   2. Found registry metadata. Loading Deployment Manifest...");
            JsonNode node = objectMapper.readTree(stream);
            @SuppressWarnings("unchecked")
            Map<String, Object> manifest = objectMapper.convertValue(node, Map.class);

            String modelId = (String) manifest.get("modelId");
            if (modelId == null) {
                modelId = (String) manifest.get("packageId");
            }
            String s3Key = "motor-power-v1".equals(modelId) ? "motor-power-v1/motor-power-v1.zip" : "anomaly-detection-v1/anomaly-detection-v1.0.0.zip";
            String presignedUrl = generatePresignedUrl(s3Key);

            manifest.put("packageUrl", presignedUrl);
            @SuppressWarnings("unchecked")
            Map<String, Object> artifact = (Map<String, Object>) manifest.get("artifact");
            if (artifact != null) {
                artifact.put("url", presignedUrl);
            }

            // Inject correlation IDs (Recommendation #15)
            manifest.put("requestId",       requestId != null ? requestId : UUID.randomUUID().toString());
            manifest.put("edgeRuntimeId",   edgeRuntimeId != null ? edgeRuntimeId : "unknown");
            manifest.put("schemaVersion",   "v1");

            log.debug("[MOCK][manifest] Returning manifest for {}: {}", deploymentRefId, manifest);
            return ResponseEntity.ok(manifest);

        } catch (IOException e) {
            log.error("[MOCK][manifest] Failed to read deployment registry for ref={}", deploymentRefId, e);
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Failed to read deployment registry", "deploymentRefId", deploymentRefId));
        }
    }

    /**
     * Returns a list of pending deployments for the calling runtime.
     * A deployment is pending if it exists in dynamicDeployments but has no status in deploymentStatusLog.
     */
    @GetMapping("/deployments/pending")
    public ResponseEntity<java.util.List<Map<String, Object>>> getPendingDeployments(
            @RequestHeader(value = "X-Edge-Runtime-Id", required = false) String edgeRuntimeId) {
        
        log.info("[MOCK] Querying pending deployments for edgeRuntimeId={}", edgeRuntimeId);
        
        java.util.List<Map<String, Object>> pendingList = new java.util.ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : dynamicDeployments.entrySet()) {
            String refId = entry.getKey();
            if (!deploymentStatusLog.containsKey(refId)) {
                Map<String, Object> pendingItem = new HashMap<>();
                pendingItem.put("deploymentRefId", refId);
                pendingList.add(pendingItem);
            }
        }
        
        log.debug("[MOCK] Returning pending deployments: {}", pendingList);
        return ResponseEntity.ok(pendingList);
    }

    // ── POST /api/v1/deployments/status ──────────────────────────────────────

    /**
     * Receives deployment lifecycle status updates from the WP500 runtime.
     *
     * <p>Request body:
     * <pre>{@code
     * {
     *   "edgeRuntimeId":  "EDGE-xxxx",
     *   "deploymentRefId": "DEPLOY-001",
     *   "packageId":       "motor-power-v1",
     *   "status":          "ACTIVE",          // STARTED | DOWNLOADING | VALIDATING | EXTRACTING | DEPLOYING | ACTIVE | FAILED
     *   "reason":          "optional reason",
     *   "requestId":       "uuid",
     *   "timestamp":       "2026-06-25T...",
     *   "schemaVersion":   "v1"
     * }
     * }</pre>
     */
    @PostMapping({"/runtime/deployment-status", "/deployments/status"})
    public ResponseEntity<Map<String, Object>> receiveDeploymentStatus(
            @RequestBody Map<String, Object> statusEvent,
            @RequestParam(value = "simulate", required = false) String simulate) {

        if ("error".equals(simulate)) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Simulated status rejection", "accepted", false));
        }

        String deploymentRefId = (String) statusEvent.getOrDefault("deploymentRefId", "unknown");
        String status          = (String) statusEvent.getOrDefault("status", "UNKNOWN");
        String edgeRuntimeId   = (String) statusEvent.getOrDefault("edgeRuntimeId", "unknown");

        deploymentStatusLog.put(deploymentRefId, status);

        log.info("[MOCK][status] Deployment status update: ref={} status={} from edgeRuntimeId={}",
                deploymentRefId, status, edgeRuntimeId);
        log.debug("[MOCK][status] Full payload: {}", statusEvent);

        return ResponseEntity.ok(Map.of(
                "accepted",      true,
                "requestId",     UUID.randomUUID().toString(),
                "schemaVersion", "v1"
        ));
    }

    // ── POST /api/v1/runtime/health ───────────────────────────────────────────

    /**
     * Receives periodic health heartbeats from the WP500 runtime.
     *
     * <p>Request body:
     * <pre>{@code
     * {
     *   "edgeRuntimeId":  "EDGE-xxxx",
     *   "requestId":       "uuid",
     *   "schemaVersion":   "v1",
     *   "timestamp":       "2026-06-25T...",
     *   "runtimeState":    "ACTIVE",
     *   "activePackageId": "motor-power-v1",
     *   "jvm": { "heapUsedMb": 128, "heapMaxMb": 512, "gcCount": 3 },
     *   "os":  { "loadAvg": 0.6, "cpuUsagePercent": 12.4 },
     *   "inference": { "totalInferences": 42, "successRate": 1.0, "avgLatencyMs": 14 }
     * }
     * }</pre>
     */
    private final ConcurrentHashMap<String, Map<String, Object>> lastHeartbeats = new ConcurrentHashMap<>();

    @PostMapping({"/runtime/heartbeat", "/runtime/health"})
    public ResponseEntity<Map<String, Object>> receiveHealthReport(
            @RequestBody Map<String, Object> healthReport,
            @RequestParam(value = "simulate", required = false) String simulate) {

        if ("error".equals(simulate)) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Simulated health rejection", "accepted", false));
        }

        String edgeRuntimeId = (String) healthReport.getOrDefault("edgeRuntimeId", "unknown");
        String runtimeState  = (String) healthReport.getOrDefault("runtimeState",  "UNKNOWN");

        log.info("[MOCK][health] Heartbeat from edgeRuntimeId={} state={}", edgeRuntimeId, runtimeState);
        log.debug("[MOCK][health] Full payload: {}", healthReport);

        Map<String, Object> heartbeat = new HashMap<>();
        if (healthReport != null) {
            heartbeat.putAll(healthReport);
        }
        heartbeat.put("timestamp", java.time.Instant.now().toString());

        String deviceId = healthReport != null ? (String) healthReport.get("deviceId") : null;
        String key = deviceId != null ? deviceId : edgeRuntimeId;
        lastHeartbeats.put(key, heartbeat);

        // Auto-register previously registered devices upon heartbeat if the mock control plane restarted
        if (!"unknown".equals(edgeRuntimeId) && !registeredDevices.containsKey(edgeRuntimeId)) {
            Map<String, Object> registration = new HashMap<>();
            registration.put("edgeRuntimeId", edgeRuntimeId);
            registration.put("version", "1.0.0");
            registration.put("capabilities", Map.of("deviceType", "Auto-Recovered-On-Heartbeat"));
            registeredDevices.put(edgeRuntimeId, registration);
            log.info("[MOCK][health] Auto-registered previously unknown edge device: {}", edgeRuntimeId);
        }

        return ResponseEntity.ok(Map.of(
                "accepted",      true,
                "requestId",     UUID.randomUUID().toString(),
                "schemaVersion", "v1"
        ));
    }

    // ── POST /api/v1/audit/events ─────────────────────────────────────────────

    /**
     * Receives audit lifecycle events from the WP500 runtime.
     *
     * <p>Request body:
     * <pre>{@code
     * {
     *   "edgeRuntimeId":  "EDGE-xxxx",
     *   "requestId":       "uuid",
     *   "schemaVersion":   "v1",
     *   "events": [
     *     {
     *       "eventType":       "MODEL_DEPLOYED",
     *       "deploymentRefId": "DEPLOY-001",
     *       "packageId":       "motor-power-v1",
     *       "timestamp":       "2026-06-25T...",
     *       "details":         "optional detail string"
     *     }
     *   ]
     * }
     * }</pre>
     */
    @PostMapping("/audit/events")
    public ResponseEntity<Map<String, Object>> receiveAuditEvents(
            @RequestBody Map<String, Object> auditBatch,
            @RequestParam(value = "simulate", required = false) String simulate) {

        if ("error".equals(simulate)) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Simulated audit rejection", "accepted", false));
        }

        String edgeRuntimeId = (String) auditBatch.getOrDefault("edgeRuntimeId", "unknown");
        Object events        = auditBatch.get("events");

        log.info("[MOCK][audit] Received audit batch from edgeRuntimeId={}, events={}",
                edgeRuntimeId, events instanceof java.util.List ? ((java.util.List<?>) events).size() : "?");
        log.debug("[MOCK][audit] Full payload: {}", auditBatch);

        return ResponseEntity.ok(Map.of(
                "accepted",      true,
                "requestId",     UUID.randomUUID().toString(),
                "schemaVersion", "v1"
        ));
    }

    // ── Diagnostics (internal only) ────────────────────────────────────────────

    /** Returns the current in-memory device registry (diagnostic use only). */
    @GetMapping("/internal/registry")
    public ResponseEntity<Map<String, Map<String, Object>>> getRegistry() {
        return ResponseEntity.ok(new HashMap<>(registeredDevices));
    }

    /** Returns the current deployment status log (diagnostic use only). */
    @GetMapping("/internal/deployments/status")
    public ResponseEntity<Map<String, String>> getDeploymentStatusLog() {
        return ResponseEntity.ok(new HashMap<>(deploymentStatusLog));
    }

    /** Returns the current in-memory heartbeat log (diagnostic use only). */
    @GetMapping("/internal/heartbeats")
    public ResponseEntity<Map<String, Map<String, Object>>> getHeartbeats() {
        return ResponseEntity.ok(new HashMap<>(lastHeartbeats));
    }

    /** Returns the current registered deployment manifests (diagnostic use only). */
    @GetMapping("/internal/deployments")
    public ResponseEntity<Map<String, Map<String, Object>>> getDynamicDeployments() {
        return ResponseEntity.ok(new HashMap<>(dynamicDeployments));
    }
}
