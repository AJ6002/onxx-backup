package com.iconnex.edge.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.iconnex.edge.configuration.RuntimeProperties;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.infrastructure.ArtifactClient;
import com.iconnex.edge.infrastructure.ChecksumValidator;
import com.iconnex.edge.infrastructure.FileStorageService;
import com.iconnex.edge.infrastructure.PackageExtractor;
import com.iconnex.edge.infrastructure.SignatureVerifier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/**
 * Orchestrates the full package download-to-activation pipeline.
 *
 * <h3>Phase 2 mitigations implemented here:</h3>
 * <ul>
 *   <li>#4  — {@code deployment-state.json} written at each pipeline stage</li>
 *   <li>#8  — Signature verification on the raw ZIP before extraction</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PackageInstallationService {

    private final ArtifactClient         artifactClient;
    private final ChecksumValidator      checksumValidator;
    private final PackageExtractor       packageExtractor;
    private final FileStorageService     fileStorageService;
    private final ModelDeploymentService modelDeploymentService;
    private final ActiveModelManager     activeModelManager;
    private final RuntimeProperties      runtimeProperties;
    private final MetricsTracker         metricsTracker;
    private final SignatureVerifier      signatureVerifier;

    private final ObjectMapper objectMapper = new ObjectMapper();

    // ─────────────────────────────────────────────────────────────────────────

    public void installPackage(String downloadUrl, String expectedChecksum) throws IOException {
        if (downloadUrl == null || (!downloadUrl.startsWith("http://") && !downloadUrl.startsWith("https://"))) {
            throw new IllegalArgumentException("Invalid download URL: " + downloadUrl);
        }
        if (expectedChecksum == null || !expectedChecksum.matches("^[a-f0-9]{64}$")) {
            throw new IllegalArgumentException("Invalid or missing SHA-256 expected checksum");
        }

        log.info("[INSTALL] Starting package installation. URL: {}", downloadUrl);
        metricsTracker.addEvent("Initiated installation process for package.");

        String rootDir     = runtimeProperties.getWorkspaceRoot();
        String tempZipName = "download-" + UUID.randomUUID() + ".zip";
        Path   tempZipPath = Paths.get(rootDir, "downloads", tempZipName);

        String uniqueDirName = "package-" + UUID.randomUUID();
        Path   extractDirPath = Paths.get(rootDir, "packages", uniqueDirName);

        // Derive a stable package label for the state file (URL basename)
        String packageLabel = downloadUrl.substring(downloadUrl.lastIndexOf('/') + 1);

        try {
            // ── 1. DOWNLOADING ────────────────────────────────────────────────
            writeDeploymentState(packageLabel, RuntimeState.DOWNLOADING);
            metricsTracker.addEvent("Connecting to host & starting artifact download from URL.");
            activeModelManager.setRuntimeState(RuntimeState.DOWNLOADING);
            artifactClient.download(downloadUrl, tempZipPath);

            // ── 2. VALIDATING (SHA-256) ───────────────────────────────────────
            writeDeploymentState(packageLabel, RuntimeState.VALIDATING);
            metricsTracker.addEvent("Verifying package SHA-256 integrity checksum.");
            activeModelManager.setRuntimeState(RuntimeState.VALIDATING);
            checksumValidator.validateSha256(tempZipPath, expectedChecksum);

            // ── 3. Signature verification (#8) — on raw ZIP before unzipping ──
            signatureVerifier.verify(tempZipPath);

            // ── 4. EXTRACTING ─────────────────────────────────────────────────
            writeDeploymentState(packageLabel, RuntimeState.EXTRACTING);
            metricsTracker.addEvent("Safely extracting zip package artifacts.");
            activeModelManager.setRuntimeState(RuntimeState.EXTRACTING);
            packageExtractor.extract(tempZipPath, extractDirPath);

            // ── 5. DEPLOYING ──────────────────────────────────────────────────
            writeDeploymentState(packageLabel, RuntimeState.DEPLOYING);
            metricsTracker.addEvent("Parsing IoMap manifest and deploying dynamic JNI ONNX model session.");
            activeModelManager.setRuntimeState(RuntimeState.DEPLOYING);
            modelDeploymentService.deployPackage(extractDirPath, expectedChecksum);

            // ── Success ───────────────────────────────────────────────────────
            clearDeploymentState();
            metricsTracker.incrementInstall(true);
            metricsTracker.addEvent("Package installation pipeline completed successfully. Model loaded.");
            log.info("[INSTALL] Package installation pipeline completed successfully.");

        } catch (Exception e) {
            metricsTracker.incrementInstall(false);
            metricsTracker.addEvent("Package installation failed: " + e.getMessage());
            log.error("[INSTALL] Package installation pipeline failed", e);

            // Cleanup extraction directory on failure
            try {
                fileStorageService.deleteDirectory(extractDirPath);
            } catch (IOException cleanupEx) {
                log.error("[INSTALL] Failed to cleanup extraction directory: {}", extractDirPath, cleanupEx);
            }

            activeModelManager.setRuntimeState(RuntimeState.DEGRADED);
            throw new IOException("Package installation pipeline failed", e);

        } finally {
            // Always cleanup the temp download ZIP
            try {
                fileStorageService.deleteFile(tempZipPath);
            } catch (IOException cleanupEx) {
                log.error("[INSTALL] Failed to delete temporary zip file: {}", tempZipPath, cleanupEx);
            }
        }
    }

    // ── Deployment state persistence (#4) ────────────────────────────────────

    /**
     * Writes (or overwrites) {@code deployment-state.json} in the workspace root
     * recording the current stage. On abnormal shutdown this file is detected by
     * {@link StartupService} to trigger cleanup.
     */
    private void writeDeploymentState(String packageId, RuntimeState state) {
        try {
            Path stateFile = Paths.get(runtimeProperties.getWorkspaceRoot(), "deployment-state.json");
            ObjectNode node = objectMapper.createObjectNode();
            node.put("state",     state.name());
            node.put("packageId", packageId);
            node.put("timestamp", java.time.Instant.now().toString());

            Files.writeString(stateFile,
                              objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node),
                              StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            log.warn("[INSTALL] Could not write deployment-state.json at stage {}: {}", state, e.getMessage());
        }
    }

    /**
     * Deletes {@code deployment-state.json} after a successful pipeline run, so
     * subsequent startups do not mistakenly detect an interrupted state.
     */
    private void clearDeploymentState() {
        try {
            Path stateFile = Paths.get(runtimeProperties.getWorkspaceRoot(), "deployment-state.json");
            Files.deleteIfExists(stateFile);
            log.debug("[INSTALL] deployment-state.json cleared after successful installation.");
        } catch (IOException e) {
            log.warn("[INSTALL] Could not clear deployment-state.json: {}", e.getMessage());
        }
    }
}
