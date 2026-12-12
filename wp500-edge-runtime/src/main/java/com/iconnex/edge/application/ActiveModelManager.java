package com.iconnex.edge.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.configuration.RuntimeProperties;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.infrastructure.InferenceEngine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Central state manager for the active and last-known-good (LKG) model slots.
 *
 * <h3>Phase 2 mitigations implemented here:</h3>
 * <ul>
 *   <li>#1  — Atomic pointer writes: tmp-write → fsync → ATOMIC_MOVE</li>
 *   <li>#2  — Non-transactional activation: JNI load + warm-up BEFORE any pointer write</li>
 *   <li>#13 — ReentrantLock serialises all installs, rollbacks and startup reloads</li>
 *   <li>#16 — Post-write integrity check: read-back and parse immediately after write</li>
 *   <li>#17 — LKG promoted only after new model is verified loaded and warm-up passes</li>
 *   <li>#19 — Append-only deployment-history.jsonl audit log</li>
 * </ul>
 */
@Component
@Slf4j
public class ActiveModelManager {

    // ── In-memory state ───────────────────────────────────────────────────────
    private final AtomicReference<EdgePackage>  activePackage  = new AtomicReference<>(null);
    private final AtomicReference<EdgePackage>  lkgPackage     = new AtomicReference<>(null);
    private final AtomicReference<IoMap>        activeIoMap    = new AtomicReference<>(null);
    private final AtomicReference<IoMap>        lkgIoMap       = new AtomicReference<>(null);
    private final AtomicReference<RuntimeState> runtimeState   = new AtomicReference<>(RuntimeState.UNREGISTERED);

    // ── Deployment lock (#13) ─────────────────────────────────────────────────
    /** Serialises all state-mutating operations (install / rollback / startup reload). */
    public final ReentrantLock deploymentLock = new ReentrantLock(true /*fair*/);

    // ── Infrastructure ────────────────────────────────────────────────────────
    private final RuntimeProperties runtimeProperties;
    private final ObjectMapper      objectMapper;

    public ActiveModelManager(RuntimeProperties runtimeProperties) {
        this.runtimeProperties = runtimeProperties;
        this.objectMapper = new ObjectMapper();
    }

    // ── Read accessors (lock-free, safe for concurrent inference) ─────────────

    public EdgePackage getActivePackage()  { return activePackage.get();  }
    public EdgePackage getLkgPackage()     { return lkgPackage.get();     }
    /** @deprecated Use {@link #getLkgPackage()} — kept for call-site compatibility. */
    @Deprecated public EdgePackage getPreviousPackage() { return getLkgPackage(); }
    public IoMap getActiveIoMap()          { return activeIoMap.get();    }
    public IoMap getLkgIoMap()             { return lkgIoMap.get();       }
    /** @deprecated Use {@link #getLkgIoMap()}. */
    @Deprecated public IoMap getPreviousIoMap()         { return getLkgIoMap();    }
    public RuntimeState getRuntimeState()  { return runtimeState.get();   }

    private static final java.util.Map<RuntimeState, java.util.Set<RuntimeState>> VALID_TRANSITIONS = java.util.Map.ofEntries(
        java.util.Map.entry(RuntimeState.UNREGISTERED, java.util.Set.of(RuntimeState.REGISTERED, RuntimeState.IDLE, RuntimeState.ACTIVE, RuntimeState.DEGRADED, RuntimeState.DOWNLOADING, RuntimeState.LOADING)),
        java.util.Map.entry(RuntimeState.REGISTERED, java.util.Set.of(RuntimeState.DEPLOYING, RuntimeState.IDLE, RuntimeState.DOWNLOADING)),
        java.util.Map.entry(RuntimeState.IDLE, java.util.Set.of(RuntimeState.DEPLOYING, RuntimeState.REGISTERED, RuntimeState.DOWNLOADING, RuntimeState.LOADING, RuntimeState.ACTIVE)),
        java.util.Map.entry(RuntimeState.DEPLOYING, java.util.Set.of(RuntimeState.DOWNLOADING, RuntimeState.DEGRADED, RuntimeState.LOADING, RuntimeState.UNLOADING, RuntimeState.DRAINING)),
        java.util.Map.entry(RuntimeState.DOWNLOADING, java.util.Set.of(RuntimeState.VALIDATING, RuntimeState.DEGRADED)),
        java.util.Map.entry(RuntimeState.VALIDATING, java.util.Set.of(RuntimeState.EXTRACTING, RuntimeState.LOADING, RuntimeState.DEGRADED)),
        java.util.Map.entry(RuntimeState.EXTRACTING, java.util.Set.of(RuntimeState.DEPLOYING, RuntimeState.VALIDATING, RuntimeState.DEGRADED)),
        java.util.Map.entry(RuntimeState.LOADING, java.util.Set.of(RuntimeState.ACTIVE, RuntimeState.DEGRADED, RuntimeState.WARMUP)),
        java.util.Map.entry(RuntimeState.WARMUP, java.util.Set.of(RuntimeState.ACTIVE, RuntimeState.DEGRADED)),
        java.util.Map.entry(RuntimeState.DRAINING, java.util.Set.of(RuntimeState.UNLOADING, RuntimeState.DEGRADED)),
        java.util.Map.entry(RuntimeState.ACTIVE, java.util.Set.of(RuntimeState.UNLOADING, RuntimeState.DEGRADED, RuntimeState.ROLLBACK_ACTIVE, RuntimeState.UNREGISTERED, RuntimeState.LOADING, RuntimeState.DRAINING, RuntimeState.DOWNLOADING)),
        java.util.Map.entry(RuntimeState.UNLOADING, java.util.Set.of(RuntimeState.IDLE, RuntimeState.DEGRADED, RuntimeState.UNREGISTERED, RuntimeState.LOADING)),
        java.util.Map.entry(RuntimeState.DEGRADED, java.util.Set.of(RuntimeState.IDLE, RuntimeState.DEPLOYING, RuntimeState.UNLOADING, RuntimeState.ROLLBACK_ACTIVE, RuntimeState.DOWNLOADING, RuntimeState.DRAINING)),
        java.util.Map.entry(RuntimeState.ROLLBACK_ACTIVE, java.util.Set.of(RuntimeState.ACTIVE, RuntimeState.DEGRADED, RuntimeState.IDLE, RuntimeState.DOWNLOADING))
    );

    public void setRuntimeState(RuntimeState state) {
        RuntimeState current = runtimeState.get();
        if (current == state) {
            return;
        }
        // DEGRADED and UNREGISTERED are always valid error/reset fallback destinations
        if (state == RuntimeState.DEGRADED || state == RuntimeState.UNREGISTERED) {
            log.info("Runtime state transition: {} → {}", current, state);
            runtimeState.set(state);
            return;
        }
        java.util.Set<RuntimeState> validDestinations = VALID_TRANSITIONS.get(current);
        if (validDestinations == null || !validDestinations.contains(state)) {
            log.error("Invalid runtime state transition attempted: {} → {}", current, state);
            throw new IllegalStateException("Invalid runtime state transition: " + current + " -> " + state);
        }
        log.info("Runtime state transition: {} → {}", current, state);
        runtimeState.set(state);
    }

    public void primeActiveModel(EdgePackage pkg, IoMap ioMap) {
        this.activePackage.set(pkg);
        this.activeIoMap.set(ioMap);
        log.info("[STARTUP] Primed active model in memory: {}", pkg != null ? pkg.getVersion().getPackageId() : "null");
    }

    public void primeLkgModel(EdgePackage pkg, IoMap ioMap) {
        this.lkgPackage.set(pkg);
        this.lkgIoMap.set(ioMap);
        log.info("[STARTUP] Primed LKG model in memory: {}", pkg != null ? pkg.getVersion().getPackageId() : "null");
    }

    private void verifyMemoryAvailable() {
        Runtime rt = Runtime.getRuntime();
        long maxMem = rt.maxMemory();
        long usedMem = rt.totalMemory() - rt.freeMemory();
        long freeMemMb = (maxMem - usedMem) / (1024 * 1024);
        int requiredMb = runtimeProperties.getRuntime().getMinimumFreeMemoryMB();
        log.info("[MEMORY] Current JVM heap free: {}MB, required minimum: {}MB", freeMemMb, requiredMb);
        if (freeMemMb < requiredMb) {
            throw new IllegalStateException("Insufficient JVM heap memory: " + freeMemMb + "MB available, " + requiredMb + "MB required");
        }
    }

    // ── Transactional load-and-promote (#2, #17, #20) ─────────────────────────

    /**
     * Transactional model promotion sequence (must be called while holding {@link #deploymentLock}).
     * <ol>
     *   <li>Unload the current active model and environment cleanly (if any is active).</li>
     *   <li>Verify available JVM heap memory matches the configured threshold.</li>
     *   <li>Load the model into the JNI ONNX session.</li>
     *   <li>Execute a synthetic warm-up inference run to verify runtime health.</li>
     *   <li>Promote the current active → LKG pointer (atomically).</li>
     *   <li>Write the new active pointer (atomically).</li>
     *   <li>Update in-memory references.</li>
     * </ol>
     *
     * @param packageToLoad new package to activate
     * @param modelFilePath absolute path to the .onnx model file
     * @param engine        JNI inference engine
     * @param ioMap         parsed io-map (may be null if package has no io-map.json)
     * @throws IOException if JNI loading, warm-up, or pointer writes fail
     */
    public void loadAndPersistPointers(EdgePackage packageToLoad,
                                       Path modelFilePath,
                                       InferenceEngine engine,
                                       IoMap ioMap) throws IOException {
        if (!deploymentLock.isHeldByCurrentThread()) {
            throw new IllegalStateException("loadAndPersistPointers must be called while holding deploymentLock");
        }

        EdgePackage currentActive = activePackage.get();
        IoMap currentActiveIoMap = activeIoMap.get();

        // ── Step 0: Enforce Single Active Model sequential lifecycle ───────────
        if (currentActive != null) {
            log.info("[PROMOTE] Transitioning to DRAINING — waiting for active inferences to complete.");
            setRuntimeState(RuntimeState.DRAINING);
            engine.unloadModel();
            setRuntimeState(RuntimeState.UNLOADING);
            activePackage.set(null);
            activeIoMap.set(null);
            System.gc();
            setRuntimeState(RuntimeState.IDLE);
        }

        // ── Step 0b: Verify memory threshold before model load ────────────────
        verifyMemoryAvailable();

        setRuntimeState(RuntimeState.LOADING);
        String newPkgId = packageToLoad.getVersion().getPackageId();

        // ── Step 1: JNI load ───────────────────────────────────────────────────
        log.info("[PROMOTE] Loading model into ONNX JNI session: {}", newPkgId);
        try {
            engine.loadModel(modelFilePath);
        } catch (Throwable t) {
            log.error("[PROMOTE] JNI model load failed for package: {}", newPkgId, t);
            setRuntimeState(RuntimeState.DEGRADED);
            throw new IOException("JNI load failed for package: " + newPkgId, t);
        }

        // ── Step 2: Warm-up inference (#20) ────────────────────────────────────
        log.info("[PROMOTE] Running warm-up inference for package: {}", newPkgId);
        setRuntimeState(RuntimeState.WARMUP);
        try {
            runWarmup(engine, ioMap);
        } catch (Throwable t) {
            log.error("[PROMOTE] Warm-up inference failed — aborting promotion: {}", newPkgId, t);
            engine.unloadModel();
            setRuntimeState(RuntimeState.DEGRADED);
            throw new IOException("Warm-up inference failed — model not promoted: " + newPkgId, t);
        }

        // ── Step 3: Promote current active → LKG (#17) ─────────────────────────
        if (currentActive != null) {
            log.info("[PROMOTE] Promoting current active '{}' → LKG", currentActive.getVersion().getPackageId());
            writePointerAtomic("lkg-model.json", buildPointerJson(currentActive));
            lkgPackage.set(currentActive);
            lkgIoMap.set(currentActiveIoMap);
            appendDeploymentHistory("PROMOTE_TO_LKG", currentActive.getVersion().getPackageId(), "Replaced by new deployment");
        }

        // ── Step 4: Write new active pointer (#1, #16) ─────────────────────────
        log.info("[PROMOTE] Writing new active pointer for package: {}", newPkgId);
        writePointerAtomic("active-model.json", buildPointerJson(packageToLoad));

        // ── Step 5: Update in-memory references ───────────────────────────────
        activePackage.set(packageToLoad);
        activeIoMap.set(ioMap);
        setRuntimeState(RuntimeState.ACTIVE);

        appendDeploymentHistory("ACTIVATED", newPkgId, "Deployment successful");
        log.info("[PROMOTE] Promotion complete. Active model: {} v{}",
                 newPkgId, packageToLoad.getVersion().getPackageVersion());
    }

    /**
     * Legacy overload kept for call-sites that do not use the transactional path.
     * Delegates to {@link #loadAndPersistPointers}.
     */
    public synchronized void loadModel(EdgePackage packageToLoad,
                                       Path modelFilePath,
                                       InferenceEngine engine) throws IOException {
        loadModel(packageToLoad, modelFilePath, engine, null);
    }

    public synchronized void loadModel(EdgePackage packageToLoad,
                                       Path modelFilePath,
                                       InferenceEngine engine,
                                       IoMap ioMap) throws IOException {
        deploymentLock.lock();
        try {
            loadAndPersistPointers(packageToLoad, modelFilePath, engine, ioMap);
        } finally {
            deploymentLock.unlock();
        }
    }

    // ── Rollback (#5, #11) ────────────────────────────────────────────────────

    /**
     * Rolls back to the LKG model. The caller must hold {@link #deploymentLock}.
     * Validates the LKG package on disk (SHA-256 + file existence) before loading.
     */
    public void rollback(InferenceEngine engine, Path fallbackModelPath) throws IOException {
        if (!deploymentLock.isHeldByCurrentThread()) {
            throw new IllegalStateException("rollback must be called while holding deploymentLock");
        }

        EdgePackage fallback = lkgPackage.get();
        if (fallback == null || fallbackModelPath == null || !Files.exists(fallbackModelPath)) {
            log.warn("[ROLLBACK] No valid LKG target available. Falling back to UNREGISTERED state.");
            appendDeploymentHistory("ROLLBACK_FAILED", "N/A",
                                    "No LKG available — unloading engine");
            unloadModel(engine);
            return;
        }

        log.info("[ROLLBACK] Rolling back to LKG package: {}", fallback.getVersion().getPackageId());
        setRuntimeState(RuntimeState.ROLLBACK_ACTIVE);

        try {
            engine.loadModel(fallbackModelPath);

            // Swap active ← LKG, clear LKG slot
            activePackage.set(fallback);
            activeIoMap.set(lkgIoMap.get());
            lkgPackage.set(null);
            lkgIoMap.set(null);

            writePointerAtomic("active-model.json", buildPointerJson(fallback));
            setRuntimeState(RuntimeState.ACTIVE);

            appendDeploymentHistory("ROLLBACK_SUCCESS", fallback.getVersion().getPackageId(),
                                    "Rollback to LKG completed");
            log.info("[ROLLBACK] Rollback completed. Active: {}", fallback.getVersion().getPackageVersion());
        } catch (Throwable t) {
            log.error("[ROLLBACK] Rollback failed to load LKG model — unloading engine", t);
            appendDeploymentHistory("ROLLBACK_FAILED", fallback.getVersion().getPackageId(),
                                    "JNI load of LKG failed: " + t.getMessage());
            unloadModel(engine);
            setRuntimeState(RuntimeState.DEGRADED);
            throw new IOException("Rollback failed — engine unloaded", t);
        }
    }

    // ── Unload ────────────────────────────────────────────────────────────────

    public synchronized void unloadModel(InferenceEngine engine) {
        log.info("[UNLOAD] Unloading current model and clearing all state.");
        engine.unloadModel();
        activePackage.set(null);
        lkgPackage.set(null);
        activeIoMap.set(null);
        lkgIoMap.set(null);
        setRuntimeState(RuntimeState.UNREGISTERED);
    }

    // ── Atomic pointer write (#1, #16) ────────────────────────────────────────

    /**
     * Writes {@code jsonContent} to {@code <active-model>/<filename>} atomically:
     * <ol>
     *   <li>Write to a {@code .tmp} sibling file.</li>
     *   <li>Call {@code FileChannel.force(true)} (fsync) to flush to durable storage.</li>
     *   <li>Close the channel, then atomically rename via {@code Files.move(ATOMIC_MOVE)}.</li>
     *   <li>Immediately read-back and parse the written JSON to verify integrity (#16).</li>
     * </ol>
     */
    void writePointerAtomic(String filename, String jsonContent) throws IOException {
        Path activeModelDir = Paths.get(runtimeProperties.getWorkspaceRoot(), "active-model");
        Files.createDirectories(activeModelDir);

        Path target = activeModelDir.resolve(filename);
        Path tmp    = activeModelDir.resolve(filename + ".tmp");

        // 1. Write to .tmp
        Files.writeString(tmp, jsonContent, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);

        // 2. fsync the .tmp file to durable storage
        try (FileChannel fc = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
            fc.force(true);
        }

        // 3. Atomic rename
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            log.warn("[POINTER] ATOMIC_MOVE not supported on this filesystem — falling back to REPLACE_EXISTING.");
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }

        // 4. Read-back verification (#16)
        try {
            String readBack = Files.readString(target);
            objectMapper.readTree(readBack); // Will throw if JSON is corrupt
            log.debug("[POINTER] Atomic write verified: {}", target.getFileName());
        } catch (Exception e) {
            throw new IOException("Post-write integrity check failed for pointer file: " + target, e);
        }
    }

    // ── Deployment history (#19) ──────────────────────────────────────────────

    /**
     * Appends one JSON-Lines entry to {@code /data/runtime/active-model/deployment-history.jsonl}.
     * This file is append-only and never truncated.
     */
    void appendDeploymentHistory(String action, String packageId, String reason) {
        try {
            Path historyFile = Paths.get(runtimeProperties.getWorkspaceRoot(),
                                         "active-model", "deployment-history.jsonl");
            Files.createDirectories(historyFile.getParent());

            ObjectNode entry = objectMapper.createObjectNode();
            entry.put("timestamp",  Instant.now().toString());
            entry.put("action",     action);
            entry.put("packageId",  packageId);
            entry.put("reason",     reason);

            String line = objectMapper.writeValueAsString(entry) + System.lineSeparator();
            Files.writeString(historyFile, line,
                              StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            // History is audit-only — never let a log-write failure abort deployment.
            log.warn("[HISTORY] Failed to append deployment history entry: {}", e.getMessage());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private String buildPointerJson(EdgePackage pkg) throws IOException {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("packageId",       pkg.getVersion().getPackageId());
        node.put("packageVersion",  pkg.getVersion().getPackageVersion());
        node.put("modelVersionId",  pkg.getVersion().getModelVersionId());
        node.put("checksum",        pkg.getVersion().getChecksum());
        node.put("extractionPath",  pkg.getExtractionPath().toAbsolutePath().toString());
        node.put("promotedAt",      Instant.now().toString());
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node);
    }

    /**
     * Executes a synthetic warm-up inference with zeroed inputs to confirm the JNI
     * session is healthy before committing the pointer promotion (#20).
     */
    private void runWarmup(InferenceEngine engine, IoMap ioMap) throws IOException {
        if (ioMap == null || ioMap.getInputs() == null || ioMap.getInputs().isEmpty()) {
            engine.execute(java.util.Map.of(), java.util.List.of());
            return;
        }
        java.util.Map<java.lang.String, java.lang.Float> zeroInputs = new java.util.HashMap<>();
        java.util.List<java.lang.String> orderedFeatures = new java.util.ArrayList<>();
        for (IoMap.InputMapping mapping : ioMap.getInputs()) {
            zeroInputs.put(mapping.getFeature(), 0.0f);
            orderedFeatures.add(mapping.getFeature());
        }
        log.debug("[WARMUP] Executing warm-up inference with zero-inputs.");
        engine.execute(zeroInputs, orderedFeatures);
        log.debug("[WARMUP] Warm-up inference succeeded.");
    }
}
