package com.iconnex.edge.application.port.dto;

import lombok.Data;

import java.util.Map;

/**
 * Resolved deployment manifest returned by AI ConneX for a given {@code deploymentRefId}.
 *
 * <p>This is the <b>frozen manifest contract</b> (Recommendation #5).
 * All fields must be treated as required unless annotated otherwise.
 *
 * <h3>Schema version: v1</h3>
 */
@Data
public class DeploymentManifestResponse {

    private String schemaVersion;      // "v1"
    private String requestId;          // correlation ID (Recommendation #15)
    private String edgeRuntimeId;      // echoed from request headers

    // — Deployment identity
    private String deploymentRefId;    // e.g. "DEPLOY-001"
    private String packageId;          // e.g. "motor-power-v1"
    private String packageVersion;     // e.g. "1.0.0"
    private String modelVersion;       // e.g. "1.0.0"
    private String configVersion;      // e.g. "1.0.0"

    // — Artifact location (Issue 3)
    private ArtifactMetadata artifact;

    @Data
    public static class ArtifactMetadata {
        private String url;
        private String checksum;
    }

    // — Lifecycle
    private String expiresAt;          // ISO-8601 timestamp (Recommendation #5 — expiry)

    // — Compatibility (Recommendation #5)
    private RuntimeCompatibility runtimeCompatibility;

    // — Signature metadata (Recommendation #5)
    private SignatureMetadata signature;

    @Data
    public static class RuntimeCompatibility {
        private int    minOnnxOpset;
        private int    maxOnnxOpset;
        private String arch;
        private String minJavaVersion;
        private String minRuntimeVersion;
    }

    @Data
    public static class SignatureMetadata {
        private String algorithm;   // e.g. "SHA256withRSA"
        private String value;       // base64-encoded signature bytes
    }
}
