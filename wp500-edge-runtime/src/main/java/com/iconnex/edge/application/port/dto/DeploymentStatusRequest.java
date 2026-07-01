package com.iconnex.edge.application.port.dto;

import lombok.Builder;
import lombok.Data;

/**
 * Deployment lifecycle status event sent to AI ConneX.
 *
 * <p>Must be dispatched at each stage of the installation pipeline:
 * {@code STARTED → DOWNLOADING → VALIDATING → EXTRACTING → DEPLOYING → ACTIVE / FAILED}.
 *
 * <h3>Schema version: v1</h3>
 */
@Data
@Builder
public class DeploymentStatusRequest {

    private String schemaVersion;     // always "v1"
    private String requestId;         // unique per-request UUID (Recommendation #15)
    private String edgeRuntimeId;     // correlation identifier (Recommendation #15)

    private String deploymentRefId;   // e.g. "DEPLOY-001"
    private String packageId;         // e.g. "motor-power-v1"
    private String status;            // STARTED | DOWNLOADING | VALIDATING | EXTRACTING | DEPLOYING | ACTIVE | FAILED
    private String reason;            // optional human-readable detail or error message

    private String timestamp;         // ISO-8601 timestamp of when this event occurred
}
