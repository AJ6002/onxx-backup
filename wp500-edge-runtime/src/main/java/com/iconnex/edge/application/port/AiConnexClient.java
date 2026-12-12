package com.iconnex.edge.application.port;

import com.iconnex.edge.application.port.dto.AuditEventBatchRequest;
import com.iconnex.edge.application.port.dto.DeploymentManifestResponse;
import com.iconnex.edge.application.port.dto.DeploymentStatusRequest;
import com.iconnex.edge.application.port.dto.HealthReportRequest;
import com.iconnex.edge.application.port.dto.RegistrationRequest;
import com.iconnex.edge.application.port.dto.RegistrationResponse;
import com.iconnex.edge.application.port.dto.InferenceResultRequest;

/**
 * Port interface defining all integration points between the WP500 Edge Runtime
 * and the AI ConneX Control Plane.
 *
 * <p>This interface is the sole boundary between application logic and the HTTP
 * transport layer. Switching from the mock server to production AI ConneX requires
 * only changing {@code wp500.ai-connex.base-url} — no business logic changes.
 *
 * <h3>Architectural notes (Phase 3 Recommendations):</h3>
 * <ul>
 *   <li>#1  — All endpoint definitions are isolated here as the draft contract.</li>
 *   <li>#4  — All paths must use {@code /api/v1/} prefix.</li>
 *   <li>#6  — Non-blocking: callers must handle failures gracefully without blocking inference.</li>
 *   <li>#14 — Idempotency: implementations must handle retry without side-effects.</li>
 *   <li>#15 — Correlation: all requests carry {@code requestId} and {@code edgeRuntimeId}.</li>
 * </ul>
 */
public interface AiConnexClient {

    /**
     * Registers this edge runtime with AI ConneX on first boot.
     *
     * <p>Implementations should be idempotent — if the device is already registered,
     * the control plane may return the same {@code edgeRuntimeId} (Recommendation #14).
     *
     * @param request device identity and capability advertisement
     * @return registration response containing the assigned {@code edgeRuntimeId}
     * @throws AiConnexClientException on any HTTP or network failure
     */
    RegistrationResponse register(RegistrationRequest request);

    /**
     * Resolves a deployment reference ID to a downloadable package manifest.
     *
     * @param deploymentRefId the reference ID assigned by AI ConneX (e.g. {@code DEPLOY-001})
     * @param edgeRuntimeId   the registered runtime ID for correlation (Recommendation #15)
     * @param requestId       unique ID for this request for end-to-end tracing
     * @return the resolved deployment manifest
     * @throws AiConnexClientException on any HTTP or network failure, or if the ref is not found
     */
    DeploymentManifestResponse resolveDeploymentManifest(String deploymentRefId,
                                                          String edgeRuntimeId,
                                                          String requestId);

    /**
     * Reports a deployment lifecycle status event to AI ConneX.
     *
     * <p>This must be called at each significant stage:
     * {@code STARTED → DOWNLOADING → VALIDATING → EXTRACTING → DEPLOYING → ACTIVE / FAILED}.
     *
     * @param request status event payload
     * @throws AiConnexClientException on any HTTP or network failure
     */
    void reportDeploymentStatus(DeploymentStatusRequest request);

    /**
     * Sends a health heartbeat to AI ConneX.
     *
     * @param report current JVM, OS, and inference metrics
     * @throws AiConnexClientException on any HTTP or network failure
     */
    void sendHealthReport(HealthReportRequest report);

    /**
     * Uploads a batch of buffered audit events to AI ConneX.
     *
     * @param batch event batch with correlation IDs
     * @throws AiConnexClientException on any HTTP or network failure
     */
    void sendAuditEvents(AuditEventBatchRequest batch);

    /**
     * Queries AI ConneX for any pending deployments assigned to this edge runtime.
     *
     * @param edgeRuntimeId the registered runtime ID
     * @return a list of pending deployment reference IDs
     * @throws AiConnexClientException on HTTP or network failure
     */
    java.util.List<String> getPendingDeployments(String edgeRuntimeId);

    /**
     * Uploads a single inference result to AI ConneX (best effort).
     *
     * @param request the inference result details (inputs, outputs, latency)
     * @throws AiConnexClientException on HTTP or network failure
     */
    void sendInferenceResult(InferenceResultRequest request);
}
