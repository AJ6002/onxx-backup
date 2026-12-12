package com.iconnex.edge.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.configuration.RuntimeProperties;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.ModelVersion;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.infrastructure.parser.IoMapParser;
import com.iconnex.edge.infrastructure.InferenceEngine;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Manages workspace bootstrapping and startup model-reload.
 *
 * <h3>Phase 2 mitigations implemented here:</h3>
 * <ul>
 *   <li>#3  — Catch {@code Throwable} during reload (covers OrtException, UnsatisfiedLinkError, OOM)</li>
 *   <li>#4  — Read {@code deployment-state.json} on boot; clean up interrupted states</li>
 *   <li>#5  — If LKG also fails to load, fall through to UNREGISTERED state gracefully</li>
 *   <li>#12 — Reload logic moved from {@code @PostConstruct} to {@code ApplicationReadyEvent}
 *             so health-check endpoints are available immediately after boot</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StartupService implements ApplicationListener<ApplicationReadyEvent> {

    private final RuntimeProperties          runtimeProperties;
    private final ActiveModelManager         activeModelManager;
    private final InferenceEngine            inferenceEngine;
    private final RuntimeRegistrationService registrationService;
    private final AuditReportingService      auditReportingService;
    private final IoMapParser                ioMapParser;

    private final ObjectMapper objectMapper = new ObjectMapper();

    // ── Workspace bootstrap (fast path, stays in @PostConstruct) ─────────────

    /**
     * Creates required workspace sub-directories synchronously at bean creation time.
     * This is intentionally kept lean — no I/O-heavy or JNI work here.
     */
    @PostConstruct
    public void initializeWorkspace() {
        String rootDir = runtimeProperties.getWorkspaceRoot();
        log.info("[STARTUP] Initializing Edge Runtime Workspace at: {}", rootDir);

        String[] subDirs = {
            "downloads", "packages", "active-model", "cache", "logs", "checksums"
        };

        for (String subDir : subDirs) {
            Path path = Paths.get(rootDir, subDir);
            try {
                if (!Files.exists(path)) {
                    Files.createDirectories(path);
                    log.info("[STARTUP] Created directory: {}", path.toAbsolutePath());
                } else {
                    log.debug("[STARTUP] Directory exists: {}", path.toAbsolutePath());
                }
            } catch (IOException e) {
                log.error("[STARTUP] Failed to create workspace directory: {}", path, e);
                throw new RuntimeException("Workspace initialization failed at: " + path, e);
            }
        }

        // Load any audit events that were buffered from the previous JVM session (Recommendation #8)
        auditReportingService.loadBufferFromDisk();
    }

    // ── Model reload on ApplicationReadyEvent (#12) ───────────────────────────

    /**
     * Triggered once the Spring application context is fully started and all HTTP
     * endpoints are ready to serve requests. Dispatches the reload on a daemon thread
     * so startup does not block health checks.
     */
    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        // Startup model reload — dispatched on a daemon thread so health checks are immediately available
        Thread reloadThread = new Thread(this::executeStartupReload, "startup-reload");
        reloadThread.setDaemon(true);
        reloadThread.start();
        log.info("[STARTUP] Startup model-reload dispatched on background thread.");

        // AI ConneX registration — non-blocking, never prevents inference startup (Recommendation #6)
        Thread registrationThread = new Thread(() -> {
            log.info("[STARTUP] Initiating AI ConneX runtime registration.");
            registrationService.ensureRegistered();
        }, "startup-registration");
        registrationThread.setDaemon(true);
        registrationThread.start();
    }

    // ── Startup reload logic ──────────────────────────────────────────────────

    /**
     * Performs the full startup reload sequence:
     * <ol>
     *   <li>Detect and clean up any interrupted deployment state (#4).</li>
     *   <li>Attempt to load the active pointer model.</li>
     *   <li>On failure, fall back to the LKG pointer (#5).</li>
     *   <li>On total failure, enter UNREGISTERED cleanly (#5).</li>
     * </ol>
     * All exceptions are caught at the broadest {@code Throwable} boundary (#3).
     */
    private void executeStartupReload() {
        activeModelManager.deploymentLock.lock();
        try {
            log.info("[STARTUP] Starting model reload sequence.");

            // ── Step 1: Interrupted state detection (#4) ──────────────────────
            handleInterruptedDeploymentState();

            // ── Step 2: Attempt active pointer load ───────────────────────────
            Path activePointerFile = resolvePointerFile("active-model.json");
            if (activePointerFile == null || !Files.exists(activePointerFile)) {
                log.info("[STARTUP] No active-model.json found — starting in UNREGISTERED state.");
                activeModelManager.setRuntimeState(RuntimeState.UNREGISTERED);
                return;
            }

            try {
                EdgePackage activePackage = readEdgePackageFromPointer(activePointerFile);
                Path modelPath = activePackage.getExtractionPath()
                                              .resolve(activePackage.getVersion().getModelVersionId());

                log.info("[STARTUP] Loading active model from pointer: {}",
                         activePackage.getVersion().getPackageId());
                inferenceEngine.loadModel(modelPath);

                // Prime active model in-memory references
                IoMap ioMap = null;
                Path ioMapPath = activePackage.getExtractionPath().resolve("io-map.json");
                if (Files.exists(ioMapPath)) {
                    try {
                        ioMap = ioMapParser.parse(ioMapPath);
                    } catch (Exception e) {
                        log.warn("[STARTUP] Failed to parse active io-map.json: {}", e.getMessage());
                    }
                }
                activeModelManager.primeActiveModel(activePackage, ioMap);

                // Directly set state (not through transactional promote — this is a reload, not a new deployment)
                activeModelManager.setRuntimeState(RuntimeState.ACTIVE);
                log.info("[STARTUP] Active model loaded successfully: {}",
                         activePackage.getVersion().getPackageId());

                // Also prime the LKG reference from disk if available
                loadLkgPointerIfPresent();

            } catch (Throwable t) {
                // Covers OrtException, UnsatisfiedLinkError, OutOfMemoryError, etc. (#3)
                log.error("[STARTUP] Active model load failed: {} — attempting LKG fallback.", t.getMessage(), t);
                attemptLkgFallback();
            }

        } finally {
            activeModelManager.deploymentLock.unlock();
        }
    }

    // ── Interrupted-state detection (#4) ─────────────────────────────────────

    private void handleInterruptedDeploymentState() {
        Path stateFile = Paths.get(runtimeProperties.getWorkspaceRoot(), "deployment-state.json");
        if (!Files.exists(stateFile)) return;

        try {
            JsonNode state = objectMapper.readTree(stateFile.toFile());
            String interruptedState = state.path("state").asText("UNKNOWN");

            log.warn("[STARTUP] Detected interrupted deployment state: '{}'. Cleaning up.", interruptedState);
            activeModelManager.appendDeploymentHistory(
                "INTERRUPTED_STATE_DETECTED", state.path("packageId").asText("unknown"),
                "Runtime found interrupted state '" + interruptedState + "' on boot — cleaning up.");

            // Clean up any orphaned temp files in the downloads directory
            cleanupDownloadsTempFiles();

            // Delete the stale state file
            Files.deleteIfExists(stateFile);
            log.info("[STARTUP] Stale deployment-state.json removed. Continuing with safe state.");

        } catch (IOException e) {
            log.warn("[STARTUP] Could not read/clean deployment-state.json: {}", e.getMessage());
        }
    }

    private void cleanupDownloadsTempFiles() {
        Path downloadsDir = Paths.get(runtimeProperties.getWorkspaceRoot(), "downloads");
        if (!Files.isDirectory(downloadsDir)) return;

        try (var stream = Files.list(downloadsDir)) {
            stream.filter(p -> p.getFileName().toString().startsWith("download-"))
                  .forEach(p -> {
                      try {
                          Files.deleteIfExists(p);
                          log.info("[STARTUP] Cleaned up orphaned temp file: {}", p.getFileName());
                      } catch (IOException e) {
                          log.warn("[STARTUP] Could not delete temp file: {}", p);
                      }
                  });
        } catch (IOException e) {
            log.warn("[STARTUP] Could not list downloads directory for cleanup: {}", e.getMessage());
        }
    }

    // ── LKG fallback (#5) ────────────────────────────────────────────────────

    private void attemptLkgFallback() {
        Path lkgPointerFile = resolvePointerFile("lkg-model.json");
        if (lkgPointerFile == null || !Files.exists(lkgPointerFile)) {
            log.warn("[STARTUP] No LKG pointer available. Entering UNREGISTERED state.");
            activeModelManager.unloadModel(inferenceEngine);
            return;
        }

        try {
            EdgePackage lkgPackage = readEdgePackageFromPointer(lkgPointerFile);
            Path lkgModelPath = lkgPackage.getExtractionPath()
                                          .resolve(lkgPackage.getVersion().getModelVersionId());

            log.info("[STARTUP] Loading LKG fallback model: {}", lkgPackage.getVersion().getPackageId());
            inferenceEngine.loadModel(lkgModelPath);

            // Prime LKG package as active, and clear the LKG slot (successful rollback)
            IoMap ioMap = null;
            Path ioMapPath = lkgPackage.getExtractionPath().resolve("io-map.json");
            if (Files.exists(ioMapPath)) {
                try {
                    ioMap = ioMapParser.parse(ioMapPath);
                } catch (Exception e) {
                    log.warn("[STARTUP] Failed to parse LKG io-map.json: {}", e.getMessage());
                }
            }
            activeModelManager.primeActiveModel(lkgPackage, ioMap);
            activeModelManager.primeLkgModel(null, null);

            activeModelManager.setRuntimeState(RuntimeState.ACTIVE);
            log.info("[STARTUP] LKG fallback loaded successfully.");

        } catch (Throwable t) {
            // LKG also failed — safe-mode: unload everything (#5)
            log.error("[STARTUP] LKG fallback also failed: {}. Entering UNREGISTERED state.", t.getMessage(), t);
            activeModelManager.unloadModel(inferenceEngine);
        }
    }

    private void loadLkgPointerIfPresent() {
        Path lkgPointerFile = resolvePointerFile("lkg-model.json");
        if (lkgPointerFile == null || !Files.exists(lkgPointerFile)) return;
        try {
            EdgePackage lkgPackage = readEdgePackageFromPointer(lkgPointerFile);
            IoMap ioMap = null;
            Path ioMapPath = lkgPackage.getExtractionPath().resolve("io-map.json");
            if (Files.exists(ioMapPath)) {
                try {
                    ioMap = ioMapParser.parse(ioMapPath);
                } catch (Exception e) {
                    log.warn("[STARTUP] Failed to parse LKG io-map.json: {}", e.getMessage());
                }
            }
            activeModelManager.primeLkgModel(lkgPackage, ioMap);
            log.debug("[STARTUP] LKG pointer primed from disk.");
        } catch (Exception e) {
            log.warn("[STARTUP] Could not read LKG pointer on startup: {}", e.getMessage());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Path resolvePointerFile(String filename) {
        return Paths.get(runtimeProperties.getWorkspaceRoot(), "active-model", filename);
    }

    /**
     * Reads a pointer JSON file and reconstructs an {@link EdgePackage} from it.
     */
    private EdgePackage readEdgePackageFromPointer(Path pointerFile) throws IOException {
        JsonNode node = objectMapper.readTree(pointerFile.toFile());

        ModelVersion version = ModelVersion.builder()
                .packageId(node.path("packageId").asText())
                .packageVersion(node.path("packageVersion").asText())
                .modelVersionId(node.path("modelVersionId").asText())
                .checksum(node.path("checksum").asText(""))
                .build();

        return EdgePackage.builder()
                .version(version)
                .extractionPath(Paths.get(node.path("extractionPath").asText()))
                .active(true)
                .build();
    }
}
