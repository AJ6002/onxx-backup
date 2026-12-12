package com.iconnex.edge.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.application.port.dto.RegistrationRequest;
import com.iconnex.edge.application.port.dto.RegistrationResponse;
import com.iconnex.edge.configuration.RuntimeProperties;
import com.iconnex.edge.domain.RuntimeState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/**
 * Manages the WP500 edge runtime identity lifecycle with AI ConneX.
 *
 * <h3>Identity lifecycle (Recommendation #3 — registration persistence):</h3>
 * <ul>
 *   <li><b>First boot:</b> Calls {@code POST /api/v1/runtime/register} and persists
 *       the returned {@code edgeRuntimeId} to {@code device-id.json}.</li>
 *   <li><b>Subsequent boots:</b> Reads {@code device-id.json} and skips re-registration
 *       unless the file is missing or corrupt.</li>
 *   <li><b>File deleted:</b> Treated as a new device — re-registers and gets a new ID.</li>
 *   <li><b>Registration failure:</b> Logged as a warning but does NOT prevent inference
 *       startup (Recommendation #6 — non-blocking startup registration).</li>
 * </ul>
 *
 * <h3>Recommendations implemented:</h3>
 * <ul>
 *   <li>#3  — Clear identity lifecycle: file-based persistence with defined edge cases.</li>
 *   <li>#6  — Registration failure never blocks inference; caught and swallowed.</li>
 *   <li>#12 — Capability advertisement included in registration payload.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RuntimeRegistrationService {

    private static final String DEVICE_ID_FILE = "device-id.json";

    private final AiConnexClient      aiConnexClient;
    private final RuntimeProperties   runtimeProperties;
    private final ObjectMapper        objectMapper;
    private final ActiveModelManager  activeModelManager;

    /**
     * Retrieves the current in-memory {@code edgeRuntimeId}, or {@code null} if not yet registered.
     */
    private volatile String edgeRuntimeId = null;

    // ── Public API ─────────────────────────────────────────────────────────────

    /**
     * Ensures the runtime is registered with AI ConneX.
     *
     * <p>Called from {@link StartupService} on {@code ApplicationReadyEvent}.
     * This method is <b>non-blocking</b> — failures are caught and logged only.
     *
     * <p>Algorithm:
     * <ol>
     *   <li>Check for an existing {@code device-id.json} in the workspace root.</li>
     *   <li>If found and valid, load the {@code edgeRuntimeId} — skip re-registration.</li>
     *   <li>If missing or corrupt, call the registration API and persist the result.</li>
     * </ol>
     */
    public void ensureRegistered() {
        try {
            Path deviceIdFile = resolveDeviceIdPath();

            if (Files.exists(deviceIdFile)) {
                loadExistingIdentity(deviceIdFile);
            } else {
                registerAndPersist(deviceIdFile);
            }

            // Transition state from UNREGISTERED -> IDLE if registration succeeded and no model loaded yet
            if (activeModelManager.getRuntimeState() == RuntimeState.UNREGISTERED) {
                activeModelManager.setRuntimeState(RuntimeState.IDLE);
            }
        } catch (AiConnexClientException e) {
            // Recommendation #6 — never block inference
            log.warn("[REGISTRATION] AI ConneX registration failed (HTTP {}): {}. " +
                     "Runtime will operate without a registered identity.",
                     e.getHttpStatus(), e.getMessage());
        } catch (Exception e) {
            log.warn("[REGISTRATION] Unexpected error during registration: {}. " +
                     "Runtime will operate without a registered identity.", e.getMessage(), e);
        }
    }

    /**
     * Returns the current {@code edgeRuntimeId} assigned by AI ConneX.
     *
     * @return the ID, or {@code "UNREGISTERED"} if registration has not completed.
     */
    public String getEdgeRuntimeId() {
        return edgeRuntimeId != null ? edgeRuntimeId : "UNREGISTERED";
    }

    /**
     * Returns {@code true} if this runtime has a persisted identity.
     */
    public boolean isRegistered() {
        return edgeRuntimeId != null;
    }

    // ── Internal ───────────────────────────────────────────────────────────────

    private void loadExistingIdentity(Path deviceIdFile) throws IOException {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> record = objectMapper.readValue(deviceIdFile.toFile(), Map.class);
            String loadedId = (String) record.get("edgeRuntimeId");

            if (loadedId == null || loadedId.isBlank()) {
                log.warn("[REGISTRATION] device-id.json exists but contains no edgeRuntimeId. Re-registering.");
                registerAndPersist(deviceIdFile);
            } else {
                this.edgeRuntimeId = loadedId;
                log.info("[REGISTRATION] Loaded existing identity from disk. edgeRuntimeId={}", edgeRuntimeId);
            }
        } catch (IOException e) {
            log.warn("[REGISTRATION] device-id.json is corrupt ({}). Re-registering.", e.getMessage());
            registerAndPersist(deviceIdFile);
        }
    }

    private void registerAndPersist(Path deviceIdFile) throws IOException {
        log.info("[REGISTRATION] No existing identity found. Registering with AI ConneX.");

        RegistrationRequest request = buildRegistrationRequest();
        RegistrationResponse response = aiConnexClient.register(request);

        if (response == null || !response.isAccepted() || response.getEdgeRuntimeId() == null) {
            throw new IllegalStateException("AI ConneX returned an invalid registration response: " + response);
        }

        this.edgeRuntimeId = response.getEdgeRuntimeId();
        log.info("[REGISTRATION] Registration accepted. edgeRuntimeId={}", edgeRuntimeId);

        persistIdentity(deviceIdFile, response);
    }

    private void persistIdentity(Path deviceIdFile, RegistrationResponse response) throws IOException {
        Map<String, Object> record = new HashMap<>();
        record.put("edgeRuntimeId",  response.getEdgeRuntimeId());
        record.put("requestId",      response.getRequestId());
        record.put("registeredAt",   java.time.Instant.now().toString());
        record.put("schemaVersion",  "v1");

        String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(record);
        Files.writeString(deviceIdFile, json,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);

        log.info("[REGISTRATION] Persisted identity to: {}", deviceIdFile.toAbsolutePath());
    }

    private RegistrationRequest buildRegistrationRequest() {
        Runtime runtime = Runtime.getRuntime();
        long totalMemMb = runtime.totalMemory() / (1024 * 1024);

        return RegistrationRequest.builder()
                .schemaVersion("v1")
                .hardwareModel("WP500")
                .arch(System.getProperty("os.arch", "unknown"))
                .osVersion(System.getProperty("os.name", "unknown") + " " + System.getProperty("os.version", ""))
                .javaVersion(System.getProperty("java.version", "unknown"))
                .onnxRuntimeVersion("1.18.0") // TODO: read from build manifest
                .runtimeVersion("1.0.0")       // TODO: read from build manifest
                .capabilities(Map.of(
                        "memoryMb", totalMemMb,
                        "osArch",   System.getProperty("os.arch", "unknown")
                ))
                .build();
    }

    private Path resolveDeviceIdPath() {
        return Paths.get(runtimeProperties.getWorkspaceRoot(), DEVICE_ID_FILE);
    }
}
