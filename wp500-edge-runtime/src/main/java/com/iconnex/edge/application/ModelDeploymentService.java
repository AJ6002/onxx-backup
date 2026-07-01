package com.iconnex.edge.application;

import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.configuration.Manifest;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.ModelVersion;
import com.iconnex.edge.infrastructure.CompatibilityValidator;
import com.iconnex.edge.infrastructure.InferenceEngine;
import com.iconnex.edge.infrastructure.ChecksumValidator;
import com.iconnex.edge.infrastructure.parser.IoMapParser;
import com.iconnex.edge.infrastructure.parser.ManifestParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;


/**
 * Orchestrates the full model deployment and rollback lifecycle.
 *
 * <h3>Phase 2 mitigations implemented here:</h3>
 * <ul>
 *   <li>#2  — Transactional promotion: all mutation occurs inside {@code deploymentLock}</li>
 *   <li>#6  — Folder retention policy: delete obsolete packages after promotion</li>
 *   <li>#7  — Compatibility validation via {@link CompatibilityValidator}</li>
 *   <li>#10 — Version compatibility matrix checked before any loading</li>
 *   <li>#11 — LKG on-disk integrity validated (SHA-256 + file existence) before rollback</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ModelDeploymentService {

    private final ManifestParser         manifestParser;
    private final IoMapParser            ioMapParser;
    private final ActiveModelManager     activeModelManager;
    private final InferenceEngine        inferenceEngine;
    private final CompatibilityValidator compatibilityValidator;
    private final ChecksumValidator      checksumValidator;

    // ── Deploy ────────────────────────────────────────────────────────────────

    /**
     * Deploys a fully-extracted and checksum-validated package into the active slot.
     *
     * <p>The deployment sequence under {@code deploymentLock}:
     * <ol>
     *   <li>Parse manifest and io-map.</li>
     *   <li>Run {@link CompatibilityValidator}.</li>
     *   <li>Delegate transactional load-and-promote to {@link ActiveModelManager}.</li>
     *   <li>Apply folder retention policy (keep active + LKG only).</li>
     * </ol>
     *
     * @param extractionDir directory containing the extracted package
     * @param checksum      expected SHA-256 of the original ZIP (stored in pointer)
     * @throws IOException on any failure; triggers automatic rollback attempt
     */
    public void deployPackage(Path extractionDir, String checksum) throws IOException {
        log.info("[DEPLOY] Starting deployment from: {}", extractionDir);

        activeModelManager.deploymentLock.lock();
        try {
            // ── 1. Parse manifest ────────────────────────────────────────────
            Path manifestPath = extractionDir.resolve("manifest.json");
            if (!Files.exists(manifestPath)) {
                throw new IOException("Package manifest.json not found in: " + extractionDir);
            }

            Manifest manifest;
            try {
                manifest = manifestParser.parse(manifestPath);
            } catch (Exception e) {
                throw new IOException("Failed to parse manifest.json", e);
            }

            // ── 2. Parse io-map (optional) ────────────────────────────────────
            Path ioMapPath = extractionDir.resolve("io-map.json");
            IoMap ioMap = null;
            if (Files.exists(ioMapPath)) {
                try {
                    ioMap = ioMapParser.parse(ioMapPath);
                } catch (Exception e) {
                    throw new IOException("Failed to parse io-map.json", e);
                }
            }

            // ── 3. Compatibility validation (#7, #10) ─────────────────────────
            compatibilityValidator.validate(manifest);
            compatibilityValidator.validateRuntimeVersion(manifest);
            compatibilityValidator.validateCrossConfigurations(manifest, ioMap);

            // ── 3b. Verify per-file checksums if defined in manifest ──────────
            verifyManifestFileChecksums(extractionDir, manifest);

            // ── 4. Validate model file exists ─────────────────────────────────
            Path modelFilePath = extractionDir.resolve(manifest.getModelFile());
            if (!Files.exists(modelFilePath)) {
                throw new IOException("Model file '" + manifest.getModelFile() + "' not found in package");
            }

            // ── 5. Build domain objects ───────────────────────────────────────
            ModelVersion modelVersion = ModelVersion.builder()
                    .packageId(manifest.getPackageId())
                    .packageVersion(manifest.getVersion())
                    .modelVersionId(manifest.getModelFile())
                    .checksum(checksum)
                    .build();

            EdgePackage edgePackage = EdgePackage.builder()
                    .version(modelVersion)
                    .extractionPath(extractionDir)
                    .active(false)
                    .build();

            // ── 6. Transactional JNI load → warm-up → pointer promotion (#2, #17, #20) ──
            activeModelManager.loadAndPersistPointers(edgePackage, modelFilePath, inferenceEngine, ioMap);
            edgePackage.setActive(true);

            // ── 7. Folder retention policy (#6) ──────────────────────────────
            applyFolderRetentionPolicy(extractionDir);

            log.info("[DEPLOY] Deployment complete. Active: {} v{}",
                     manifest.getPackageId(), manifest.getVersion());

        } catch (Exception e) {
            log.error("[DEPLOY] Deployment failed — triggering rollback: {}", e.getMessage(), e);
            rollbackCurrentDeployment("Automatic rollback after failed deployment: " + e.getMessage());
            throw (e instanceof IOException) ? (IOException) e : new IOException("Deployment failed", e);
        } finally {
            activeModelManager.deploymentLock.unlock();
        }
    }

    // ── Rollback (#11) ────────────────────────────────────────────────────────

    /**
     * Rolls back to the LKG model. Validates LKG on-disk integrity (file existence
     * and SHA-256 checksum) BEFORE attempting to reload the engine.
     *
     * @param reason human-readable reason for audit log
     */
    public void rollbackCurrentDeployment(String reason) {
        activeModelManager.deploymentLock.lock();
        try {
            EdgePackage lkg = activeModelManager.getLkgPackage();
            if (lkg == null) {
                log.warn("[ROLLBACK] No LKG package available — unloading engine.");
                activeModelManager.unloadModel(inferenceEngine);
                return;
            }

            Path lkgModelPath = lkg.getExtractionPath()
                                   .resolve(lkg.getVersion().getModelVersionId());

            // ── LKG on-disk integrity check (#11) ─────────────────────────────
            try {
                Path lkgManifestPath = lkg.getExtractionPath().resolve("manifest.json");
                if (!Files.exists(lkgManifestPath)) {
                    throw new IOException("LKG manifest.json missing from " + lkg.getExtractionPath());
                }
                Manifest lkgManifest = manifestParser.parse(lkgManifestPath);
                if (lkgManifest.getFiles() != null && !lkgManifest.getFiles().isEmpty()) {
                    verifyManifestFileChecksums(lkg.getExtractionPath(), lkgManifest);
                } else {
                    log.warn("[ROLLBACK] LKG manifest contains no files list. Falling back to existence and size checks.");
                    if (!Files.exists(lkgModelPath)) {
                        throw new IOException("LKG model file missing: " + lkgModelPath);
                    }
                    long fileSize = Files.size(lkgModelPath);
                    if (fileSize == 0) {
                        throw new IOException("LKG model file is empty (0 bytes): " + lkgModelPath);
                    }
                }
                log.info("[ROLLBACK] LKG integrity check passed.");
            } catch (Exception integrityEx) {
                log.error("[ROLLBACK] LKG failed integrity check: {} — cannot rollback safely. Unloading engine.",
                          integrityEx.getMessage());
                activeModelManager.unloadModel(inferenceEngine);
                return;
            }

            // ── Execute rollback ───────────────────────────────────────────────
            try {
                activeModelManager.rollback(inferenceEngine, lkgModelPath);
            } catch (IOException rollbackEx) {
                log.error("[ROLLBACK] Critical failure: rollback itself failed — engine unloaded.", rollbackEx);
            }
        } finally {
            activeModelManager.deploymentLock.unlock();
        }
    }

    /** Overload for call-sites that don't provide a reason (e.g. the old API). */
    public void rollbackCurrentDeployment() {
        rollbackCurrentDeployment("Manual rollback requested");
    }

    private void verifyManifestFileChecksums(Path baseDir, Manifest manifest) throws IOException {
        if (manifest.getFiles() != null && !manifest.getFiles().isEmpty()) {
            log.info("[INTEGRITY] Verifying checksums for {} files listed in manifest.", manifest.getFiles().size());
            for (Manifest.ManifestFile fileEntry : manifest.getFiles()) {
                Path filePath = baseDir.resolve(fileEntry.getName());
                if (!Files.exists(filePath)) {
                    throw new IOException("Manifest file '" + fileEntry.getName() + "' not found in package directory: " + baseDir);
                }
                checksumValidator.validateSha256(filePath, fileEntry.getSha256());
            }
            log.info("[INTEGRITY] All manifest files successfully validated.");
        } else {
            log.warn("[INTEGRITY] Manifest does not contain a 'files' list. Skipping per-file checksum validation.");
        }
    }

    // ── Folder retention policy (#6) ─────────────────────────────────────────

    /**
     * Keeps the newly active and LKG package directories; deletes all others
     * under {@code /data/runtime/packages/}.
     *
     * @param newlyActiveDir the extraction dir of the package just activated
     */
    private void applyFolderRetentionPolicy(Path newlyActiveDir) {
        Path packagesRoot = Paths.get(activeModelManager.getActivePackage() != null
                ? newlyActiveDir.getParent().toString()
                : "/data/runtime/packages");

        EdgePackage lkg = activeModelManager.getLkgPackage();
        Path lkgDir     = (lkg != null) ? lkg.getExtractionPath() : null;

        try (Stream<Path> dirs = Files.list(packagesRoot)) {
            List<Path> obsolete = dirs
                    .filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("package-"))
                    .filter(p -> !p.equals(newlyActiveDir))
                    .filter(p -> lkgDir == null || !p.equals(lkgDir))
                    .collect(Collectors.toList());

            for (Path dir : obsolete) {
                log.info("[RETENTION] Deleting obsolete package directory: {}", dir);
                deleteDirectoryRecursive(dir);
            }
            if (!obsolete.isEmpty()) {
                log.info("[RETENTION] Cleaned up {} obsolete package(s).", obsolete.size());
            }
        } catch (IOException e) {
            // Retention failure must never abort a successful deployment
            log.warn("[RETENTION] Failed to apply folder retention policy: {}", e.getMessage());
        }
    }

    private void deleteDirectoryRecursive(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                .forEach(p -> {
                    try { Files.deleteIfExists(p); }
                    catch (IOException e) { log.warn("[RETENTION] Could not delete: {}", p); }
                });
        } catch (IOException e) {
            log.warn("[RETENTION] Failed to walk directory for deletion: {}", dir);
        }
    }
}

