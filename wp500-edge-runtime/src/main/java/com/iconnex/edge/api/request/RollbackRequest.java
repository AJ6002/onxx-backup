package com.iconnex.edge.api.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request body for {@code POST /api/v1/models/rollback}.
 *
 * <p>Mitigation #18 — rollback API accepts intent + metadata rather than exposing
 * implementation details.</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RollbackRequest {

    /**
     * Human-readable reason for the rollback request.
     * Required — written to the deployment audit log.
     * <p>Examples: {@code "prediction_drift"}, {@code "high_error_rate"}, {@code "manual_override"}</p>
     */
    @NotBlank(message = "reason is required and must not be blank")
    private String reason;

    /**
     * Optional target package ID. Currently informational only — the runtime
     * always rolls back to the current LKG slot. Reserved for future pinned-rollback support.
     */
    private String targetPackageId;
}
