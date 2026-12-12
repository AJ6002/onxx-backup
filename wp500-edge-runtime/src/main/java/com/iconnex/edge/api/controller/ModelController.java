package com.iconnex.edge.api.controller;

import com.iconnex.edge.api.request.InstallByReferenceRequest;
import com.iconnex.edge.api.request.LoadModelRequest;
import com.iconnex.edge.api.request.RollbackRequest;
import com.iconnex.edge.api.response.ModelInfoResponse;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.DeploymentService;
import com.iconnex.edge.application.MetricsTracker;
import com.iconnex.edge.application.ModelDeploymentService;
import com.iconnex.edge.application.PackageInstallationService;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.RuntimeState;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * REST controller for model lifecycle operations.
 *
 * <h3>Phase 2 mitigations implemented here:</h3>
 * <ul>
 *   <li>#14 — Rollback endpoint logs caller IP and rollback reason for audit</li>
 *   <li>#18 — Rollback accepts intent + metadata (not implementation internals)</li>
 * </ul>
 *
 * <h3>Phase 3 additions:</h3>
 * <ul>
 *   <li>POST /api/v1/deployments/install — AI ConneX-driven install via {@code deploymentRefId}</li>
 * </ul>
 *
 * <h3>Endpoints</h3>
 * <pre>
 *   GET  /api/v1/models/current          — Active model info
 *   POST /api/v1/models/install          — Trigger package install via direct URL (legacy)
 *   POST /api/v1/models/rollback         — Trigger rollback to LKG
 *   POST /api/v1/deployments/install     — Trigger install via AI ConneX deployment reference
 * </pre>
 */
@RestController
@RequiredArgsConstructor
@Slf4j
@CrossOrigin
public class ModelController {

    private final ActiveModelManager         activeModelManager;
    private final PackageInstallationService packageInstallationService;
    private final ModelDeploymentService     modelDeploymentService;
    private final DeploymentService          deploymentService;
    private final MetricsTracker             metricsTracker;
    private final com.iconnex.edge.infrastructure.InferenceEngine inferenceEngine;

    private final java.util.concurrent.ExecutorService deploymentExecutor = 
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "deployment-worker");
            t.setDaemon(true);
            return t;
        });

    // ── GET /api/v1/models/current ────────────────────────────────────────────

    @GetMapping("/api/v1/models/current")
    public ResponseEntity<ModelInfoResponse> getCurrentModel() {
        EdgePackage activePkg = activeModelManager.getActivePackage();
        if (activePkg == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        RuntimeState state = activeModelManager.getRuntimeState();
        ModelInfoResponse response = ModelInfoResponse.builder()
                .packageId(activePkg.getVersion().getPackageId())
                .version(activePkg.getVersion().getPackageVersion())
                .modelFile(activePkg.getVersion().getModelVersionId())
                .runtimeState(state)
                .loaded(state == RuntimeState.ACTIVE || state == RuntimeState.ROLLBACK_ACTIVE)
                .build();
        return ResponseEntity.ok(response);
    }

    // ── POST /api/v1/models/install (direct-URL, legacy) ─────────────────────

    @PostMapping("/api/v1/models/install")
    public ResponseEntity<Void> installModel(@Valid @RequestBody LoadModelRequest request) {
        RuntimeState state = activeModelManager.getRuntimeState();
        if (state == RuntimeState.DOWNLOADING || state == RuntimeState.VALIDATING
                || state == RuntimeState.EXTRACTING || state == RuntimeState.DEPLOYING) {
            metricsTracker.addEvent("Install request rejected: active install in progress (state=" + state + ").");
            log.warn("[INSTALL] Rejected: installation already in progress (state: {})", state);
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        metricsTracker.addEvent("Accepted install request for URL: " + request.getDownloadUrl());
        log.info("[INSTALL] Triggering async package installation for URL: {}", request.getDownloadUrl());

        deploymentExecutor.submit(() -> {
            try {
                packageInstallationService.installPackage(request.getDownloadUrl(), request.getChecksum());
            } catch (Exception e) {
                log.error("[INSTALL] Asynchronous package installation failed", e);
            }
        });

        return ResponseEntity.accepted().build();
    }

    // ── POST /api/v1/deployments/install (AI ConneX-driven) ──────────────────

    /**
     * Triggers a deployment using an AI ConneX deployment reference ID.
     *
     * <p>The runtime calls AI ConneX to resolve the {@code deploymentRefId} into a manifest,
     * then downloads, validates, extracts, and activates the package. Status events are
     * reported back to AI ConneX at each stage.
     *
     * @param request body containing the {@code deploymentRefId}
     */
    @PostMapping("/api/v1/deployments/install")
    public ResponseEntity<Void> installByDeploymentReference(
            @Valid @RequestBody InstallByReferenceRequest request) {

        RuntimeState state = activeModelManager.getRuntimeState();
        if (state == RuntimeState.DOWNLOADING || state == RuntimeState.VALIDATING
                || state == RuntimeState.EXTRACTING || state == RuntimeState.DEPLOYING) {
            metricsTracker.addEvent("Deploy-ref install rejected: active install in progress (state=" + state + ").");
            log.warn("[DEPLOY-INSTALL] Rejected: installation already in progress (state: {})", state);
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        String deploymentRefId = request.getDeploymentRefId();
        metricsTracker.addEvent("Accepted AI ConneX deployment install. ref=" + deploymentRefId);
        log.info("[DEPLOY-INSTALL] Triggering async AI ConneX deployment. ref={}", deploymentRefId);

        deploymentExecutor.submit(() -> {
            try {
                deploymentService.resolveAndInstall(deploymentRefId);
            } catch (Exception e) {
                log.error("[DEPLOY-INSTALL] AI ConneX deployment failed for ref={}", deploymentRefId, e);
            }
        });

        return ResponseEntity.accepted().build();
    }

    // ── POST /api/v1/models/rollback (#14, #18) ───────────────────────────────

    /**
     * Triggers a rollback to the current Last-Known-Good (LKG) model slot.
     *
     * <p>The caller IP and reason are logged to the deployment audit trail. Returns
     * {@code 409 Conflict} if a deployment lock is currently held by another operation.</p>
     *
     * @param request  rollback intent containing mandatory reason and optional targetPackageId
     * @param httpRequest injected to extract caller IP for audit (#14)
     */
    @PostMapping("/api/v1/models/rollback")
    public ResponseEntity<Void> triggerRollback(@Valid @RequestBody RollbackRequest request,
                                                HttpServletRequest httpRequest) {
        String callerIp = extractCallerIp(httpRequest);

        log.warn("[ROLLBACK] Manual rollback triggered by {} — reason: '{}', targetPackageId: '{}'",
                 callerIp, request.getReason(), request.getTargetPackageId());

        // Guard manual rollback against busy deployment states
        RuntimeState state = activeModelManager.getRuntimeState();
        if (state == RuntimeState.DOWNLOADING || state == RuntimeState.VALIDATING
                || state == RuntimeState.EXTRACTING || state == RuntimeState.DEPLOYING
                || state == RuntimeState.LOADING || state == RuntimeState.UNLOADING
                || state == RuntimeState.ROLLBACK_ACTIVE) {
            metricsTracker.addEvent("Rollback request rejected: installation/deployment already in progress (state=" + state + ").");
            log.warn("[ROLLBACK] Rejected: installation/deployment already in progress (state: {})", state);
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        // Reject if a deployment lock is currently held by another operation
        if (activeModelManager.deploymentLock.isLocked()
                && !activeModelManager.deploymentLock.isHeldByCurrentThread()) {
            log.warn("[ROLLBACK] Rejected: deployment lock is currently held by another operation.");
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        metricsTracker.addEvent("Manual rollback requested by " + callerIp + " — reason: " + request.getReason());

        // Execute rollback asynchronously to return immediately (#18 — non-blocking intent API)
        deploymentExecutor.submit(() -> {
            try {
                modelDeploymentService.rollbackCurrentDeployment(
                    "Manual rollback by " + callerIp + ": " + request.getReason());
            } catch (Exception e) {
                log.error("[ROLLBACK] Asynchronous rollback failed", e);
            }
        });

        return ResponseEntity.accepted().build();
    }

    // ── POST /api/v1/runtime/unload (Phase 3 Manual Unload) ──────────────────

    /**
     * Gracefully unloads the active model and releases all JNI/ONNX native memory resources.
     */
    @PostMapping("/api/v1/runtime/unload")
    public ResponseEntity<java.util.Map<String, Object>> unloadCurrentModel() {
        activeModelManager.deploymentLock.lock();
        try {
            if (activeModelManager.getActivePackage() == null) {
                return ResponseEntity.ok(java.util.Map.of("message", "No active model to unload", "success", true));
            }
            log.info("[API-UNLOAD] API requested manual model unload.");
            activeModelManager.setRuntimeState(RuntimeState.UNLOADING);
            activeModelManager.unloadModel(inferenceEngine);
            System.gc();
            activeModelManager.setRuntimeState(RuntimeState.IDLE);
            metricsTracker.addEvent("Manual model unload completed successfully.");
            return ResponseEntity.ok(java.util.Map.of("message", "Model unloaded successfully", "success", true));
        } finally {
            activeModelManager.deploymentLock.unlock();
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Extracts the real client IP from the request, honouring standard proxy headers.
     */
    private String extractCallerIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
