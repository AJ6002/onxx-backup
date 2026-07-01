package com.iconnex.edge.application;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.application.port.dto.AuditEventBatchRequest;
import com.iconnex.edge.configuration.RuntimeProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages audit event buffering and background upload to AI ConneX.
 *
 * <h3>Architecture (Recommendation #8 — audit event buffering):</h3>
 * <ol>
 *   <li>Events are appended to an in-memory buffer immediately when {@link #record} is called.</li>
 *   <li>A background scheduler periodically attempts to upload buffered events to AI ConneX.</li>
 *   <li>If AI ConneX is unreachable, events remain buffered and are retried on the next cycle.</li>
 *   <li>On shutdown, buffered events are persisted to {@code audit-buffer.json} in the workspace.</li>
 *   <li>On startup, any persisted events are reloaded into the in-memory buffer.</li>
 * </ol>
 *
 * <p>This ensures no audit events are silently lost due to transient outages.
 *
 * <h3>Recommendations implemented:</h3>
 * <ul>
 *   <li>#8  — Events are buffered locally until successfully uploaded.</li>
 *   <li>#15 — All batches carry {@code edgeRuntimeId} and a unique {@code requestId}.</li>
 * </ul>
 */
@Service
@EnableScheduling
@RequiredArgsConstructor
@Slf4j
public class AuditReportingService {

    private static final String AUDIT_BUFFER_SUBDIR = "cache/audit";
    private static final String AUDIT_BUFFER_FILE   = "audit-buffer.json";

    private final AiConnexClient             aiConnexClient;
    private final RuntimeRegistrationService registrationService;
    private final RuntimeProperties          runtimeProperties;
    private final ObjectMapper               objectMapper;

    /**
     * Thread-safe in-memory buffer. Events are appended here immediately,
     * then drained and uploaded on each scheduler tick.
     */
    private final CopyOnWriteArrayList<AuditEventBatchRequest.AuditEvent> buffer =
            new CopyOnWriteArrayList<>();

    // ── Public API ─────────────────────────────────────────────────────────────

    /**
     * Records an audit event into the local buffer for asynchronous upload.
     *
     * @param eventType       e.g. {@code MODEL_DEPLOYED}, {@code MODEL_ROLLBACK}, {@code INSTALL_FAILED}
     * @param deploymentRefId deployment reference (may be {@code null} for non-deployment events)
     * @param packageId       package identifier (may be {@code null})
     * @param details         optional human-readable context
     */
    public void record(String eventType, String deploymentRefId, String packageId, String details) {
        AuditEventBatchRequest.AuditEvent event = AuditEventBatchRequest.AuditEvent.builder()
                .eventType(eventType)
                .deploymentRefId(deploymentRefId)
                .packageId(packageId)
                .requestId(UUID.randomUUID().toString())
                .timestamp(Instant.now().toString())
                .details(details)
                .build();

        buffer.add(event);
        log.debug("[AUDIT] Buffered event: type={} ref={} packageId={}", eventType, deploymentRefId, packageId);
    }

    /**
     * Loads any events persisted in {@code audit-buffer.json} back into the in-memory buffer.
     * Called by {@link StartupService} after workspace initialisation.
     */
    public void loadBufferFromDisk() {
        Path bufferFile = resolveBufferPath();
        if (!Files.exists(bufferFile)) return;

        boolean loaded = false;
        try (java.io.InputStream is = Files.newInputStream(bufferFile)) {
            List<AuditEventBatchRequest.AuditEvent> persisted = objectMapper.readValue(
                    is,
                    new TypeReference<>() {});

            if (persisted != null && !persisted.isEmpty()) {
                buffer.addAll(persisted);
                log.info("[AUDIT] Loaded {} persisted audit events from disk.", persisted.size());
                loaded = true;
            }
        } catch (IOException e) {
            log.warn("[AUDIT] Could not load audit-buffer.json: {}", e.getMessage());
        }

        if (loaded || buffer.isEmpty()) {
            try {
                Files.deleteIfExists(bufferFile);
            } catch (IOException e) {
                log.warn("[AUDIT] Could not delete audit-buffer.json: {}", e.getMessage());
            }
        }
    }

    /**
     * Persists the current buffer to disk for durability across JVM restarts.
     * Should be called on application shutdown.
     */
    public void persistBufferToDisk() {
        if (buffer.isEmpty()) return;
        try {
            List<AuditEventBatchRequest.AuditEvent> snapshot = new ArrayList<>(buffer);
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(snapshot);
            Path bufferFile = resolveBufferPath();
            Files.writeString(bufferFile, json,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.info("[AUDIT] Persisted {} buffered events to disk.", snapshot.size());
        } catch (IOException e) {
            log.error("[AUDIT] Could not persist audit buffer to disk: {}", e.getMessage());
        }
    }

    // ── Scheduler ─────────────────────────────────────────────────────────────

    /**
     * Drains the buffer and attempts to upload to AI ConneX.
     * Fires every 30 seconds by default (configurable via {@code wp500.ai-connex.audit.interval-ms}).
     */
    @Scheduled(fixedRateString = "${wp500.ai-connex.audit.interval-ms:30000}")
    public void uploadBufferedEvents() {
        if (buffer.isEmpty()) return;
        if (!registrationService.isRegistered()) {
            log.debug("[AUDIT] Skipping upload — runtime not yet registered.");
            return;
        }

        List<AuditEventBatchRequest.AuditEvent> snapshot = new ArrayList<>(buffer);
        log.info("[AUDIT] Attempting to upload {} buffered events.", snapshot.size());

        AuditEventBatchRequest batch = AuditEventBatchRequest.builder()
                .schemaVersion("v1")
                .requestId(UUID.randomUUID().toString())
                .edgeRuntimeId(registrationService.getEdgeRuntimeId())
                .events(snapshot)
                .build();

        try {
            aiConnexClient.sendAuditEvents(batch);
            // Upload succeeded — remove only the events we just sent
            buffer.removeAll(snapshot);
            log.info("[AUDIT] Successfully uploaded {} events. Buffer remaining: {}", snapshot.size(), buffer.size());
        } catch (AiConnexClientException e) {
            log.warn("[AUDIT] Upload failed (HTTP {}): {}. Events remain buffered for retry.",
                    e.getHttpStatus(), e.getMessage());
        } catch (Exception e) {
            log.warn("[AUDIT] Unexpected upload error: {}. Events remain buffered.", e.getMessage());
        }
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private Path resolveBufferPath() {
        Path dir = Paths.get(runtimeProperties.getWorkspaceRoot(), AUDIT_BUFFER_SUBDIR);
        try {
            if (!Files.exists(dir)) Files.createDirectories(dir);
        } catch (IOException e) {
            log.warn("[AUDIT] Could not create audit buffer directory: {}", dir);
        }
        return dir.resolve(AUDIT_BUFFER_FILE);
    }
}
