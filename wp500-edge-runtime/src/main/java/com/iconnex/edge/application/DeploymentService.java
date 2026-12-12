package com.iconnex.edge.application;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.application.port.dto.DeploymentManifestResponse;
import com.iconnex.edge.application.port.dto.DeploymentStatusRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

/**
 * Orchestrates AI ConneX-driven deployments.
 *
 * <p>This service has a clear, narrow responsibility (Recommendation #9 — Single Responsibility):
 * <ol>
 *   <li><b>Resolve:</b> Convert a {@code deploymentRefId} into a downloadable manifest via AI ConneX.</li>
 *   <li><b>Install:</b> Delegate the download → validate → extract → deploy pipeline to
 *       {@link PackageInstallationService}.</li>
 *   <li><b>Report:</b> Dispatch status events ({@code STARTED}, {@code ACTIVE}, {@code FAILED})
 *       to AI ConneX via {@link AiConnexClient}.</li>
 * </ol>
 *
 * <p>It does NOT handle heartbeats, registration, or audit buffering — those are delegated
 * to their respective services.
 *
 * <h3>Recommendations implemented:</h3>
 * <ul>
 *   <li>#6  — Status reporting failures are logged but do not abort the install pipeline.</li>
 *   <li>#9  — Narrow responsibility: resolve + trigger install + report status only.</li>
 *   <li>#14 — Each deploy call generates a unique {@code requestId} for idempotency tracing.</li>
 *   <li>#15 — All status events carry {@code edgeRuntimeId} and {@code requestId}.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DeploymentService {

    private final AiConnexClient              aiConnexClient;
    private final PackageInstallationService  packageInstallationService;
    private final RuntimeRegistrationService  registrationService;

    // ── Public API ─────────────────────────────────────────────────────────────

    /**
     * Resolves and installs a deployment by its AI ConneX reference ID.
     *
     * <p>Execution sequence:
     * <ol>
     *   <li>Report {@code STARTED} to AI ConneX.</li>
     *   <li>Resolve manifest from AI ConneX ({@code GET /api/v1/deployments/by-reference/{id}}).</li>
     *   <li>Invoke {@link PackageInstallationService#installPackage(String, String)} with the resolved URL + checksum.</li>
     *   <li>Report {@code ACTIVE} on success or {@code FAILED} on any exception.</li>
     * </ol>
     *
     * @param deploymentRefId the reference ID from AI ConneX (e.g. {@code DEPLOY-001})
     * @throws IOException on installation pipeline failure
     */
    public void resolveAndInstall(String deploymentRefId) throws IOException {
        if (deploymentRefId == null || deploymentRefId.isBlank()) {
            throw new IllegalArgumentException("deploymentRefId must not be null or blank");
        }
        if (!deploymentRefId.matches("^DEPLOY-[A-Za-z0-9-]+$")) {
            throw new IllegalArgumentException("Invalid deploymentRefId format: " + deploymentRefId);
        }

        String requestId     = UUID.randomUUID().toString();
        String edgeRuntimeId = registrationService.getEdgeRuntimeId();

        log.info("[DEPLOY-SVC] Starting AI ConneX deployment. ref={} edgeRuntimeId={} requestId={}",
                deploymentRefId, edgeRuntimeId, requestId);

        // ── 1. Report STARTED ──────────────────────────────────────────────────
        reportStatus(deploymentRefId, null, "STARTED", null, edgeRuntimeId, requestId);

        // ── 2. Resolve manifest ────────────────────────────────────────────────
        DeploymentManifestResponse manifest;
        try {
            manifest = aiConnexClient.resolveDeploymentManifest(deploymentRefId, edgeRuntimeId, requestId);
        } catch (AiConnexClientException e) {
            log.error("[DEPLOY-SVC] Failed to resolve manifest for ref={}: {} (HTTP {})",
                    deploymentRefId, e.getMessage(), e.getHttpStatus());
            reportStatus(deploymentRefId, null, "FAILED",
                    "Manifest resolution failed: " + e.getMessage(), edgeRuntimeId, requestId);
            throw new IOException("Failed to resolve deployment manifest for: " + deploymentRefId, e);
        }

        if (manifest == null || manifest.getArtifact() == null || manifest.getArtifact().getUrl() == null) {
            String reason = "AI ConneX returned null or incomplete manifest for ref=" + deploymentRefId;
            log.error("[DEPLOY-SVC] {}", reason);
            reportStatus(deploymentRefId, null, "FAILED", reason, edgeRuntimeId, requestId);
            throw new IOException(reason);
        }

        // ── 2.1 Verify URL Expiration (Issue 7) ───────────────────────────────
        if (manifest.getExpiresAt() != null) {
            Instant expiresInstant = null;
            try {
                expiresInstant = Instant.parse(manifest.getExpiresAt());
            } catch (Exception parseEx) {
                log.warn("[DEPLOY-SVC] Could not parse manifest expiresAt timestamp: {}", manifest.getExpiresAt());
            }
            if (expiresInstant != null && Instant.now().isAfter(expiresInstant)) {
                String reason = "Deployment manifest download URL has expired. Expiry: " + manifest.getExpiresAt();
                log.error("[DEPLOY-SVC] {}", reason);
                reportStatus(deploymentRefId, manifest.getPackageId(), "FAILED", reason, edgeRuntimeId, requestId);
                throw new IOException(reason);
            }
        }

        log.info("[DEPLOY-SVC] Manifest resolved via Deployment Registry.");
        log.info("[DEPLOY-SVC]   Package ID:      {}", manifest.getPackageId());
        log.info("[DEPLOY-SVC]   Version:         {}", manifest.getPackageVersion());
        log.info("[DEPLOY-SVC]   Download URL:    {}", manifest.getArtifact().getUrl());

        // ── 3. Execute installation pipeline ──────────────────────────────────
        try {
            packageInstallationService.installPackage(manifest.getArtifact().getUrl(), manifest.getArtifact().getChecksum());
        } catch (IOException installEx) {
            log.error("[DEPLOY-SVC] Installation pipeline failed for ref={}: {}", deploymentRefId, installEx.getMessage());
            reportStatus(deploymentRefId, manifest.getPackageId(), "FAILED",
                    "Installation failed: " + installEx.getMessage(), edgeRuntimeId, requestId);
            throw installEx;
        }

        // ── 4. Report ACTIVE ───────────────────────────────────────────────────
        reportStatus(deploymentRefId, manifest.getPackageId(), "ACTIVE",
                "Deployment completed successfully.", edgeRuntimeId, requestId);
        log.info("[DEPLOY-SVC] Deployment complete. ref={} packageId={}", deploymentRefId, manifest.getPackageId());
    }

    // ── Internal ───────────────────────────────────────────────────────────────

    /**
     * Dispatches a status event to AI ConneX. Failures are swallowed — they must never
     * abort the installation pipeline (Recommendation #6).
     */
    private void reportStatus(String deploymentRefId, String packageId, String status,
                               String reason, String edgeRuntimeId, String requestId) {
        try {
            DeploymentStatusRequest statusRequest = DeploymentStatusRequest.builder()
                    .schemaVersion("v1")
                    .requestId(UUID.randomUUID().toString())
                    .edgeRuntimeId(edgeRuntimeId)
                    .deploymentRefId(deploymentRefId)
                    .packageId(packageId)
                    .status(status)
                    .reason(reason)
                    .timestamp(Instant.now().toString())
                    .build();

            aiConnexClient.reportDeploymentStatus(statusRequest);
            log.debug("[DEPLOY-SVC] Status reported: ref={} status={}", deploymentRefId, status);
        } catch (Exception e) {
            // Recommendation #6 — reporting failure must never abort the pipeline
            log.warn("[DEPLOY-SVC] Could not report status '{}' for ref={}: {}", status, deploymentRefId, e.getMessage());
        }
    }
}
