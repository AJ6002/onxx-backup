package com.iconnex.edge.application.port.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Batch of audit events to be uploaded to AI ConneX.
 *
 * <p>Events are buffered locally and uploaded in batches to handle
 * connectivity interruptions (Recommendation #8 — audit event buffering).
 *
 * <h3>Schema version: v1</h3>
 */
@Data
@Builder
public class AuditEventBatchRequest {

    private String schemaVersion;   // always "v1"
    private String requestId;       // unique per-batch UUID (Recommendation #15)
    private String edgeRuntimeId;   // runtime identity (Recommendation #15)

    private List<AuditEvent> events;

    @Data
    @Builder
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class AuditEvent {

        private String eventType;        // MODEL_DEPLOYED | MODEL_ROLLBACK | INSTALL_FAILED | STARTUP | etc.
        private String deploymentRefId;  // correlation with the deployment (may be null for startup events)
        private String packageId;        // package involved (may be null)
        private String requestId;        // per-event request ID (Recommendation #15)
        private String timestamp;        // ISO-8601
        private String details;          // optional human-readable context
    }
}
