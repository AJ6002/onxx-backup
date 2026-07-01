package com.iconnex.edge.api.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * Request body for {@code POST /api/v1/deployments/install}.
 *
 * <p>Triggers an AI ConneX-driven deployment using a reference ID. The WP500 runtime
 * resolves the reference to a manifest and download URL via the AI ConneX control plane.
 */
@Data
public class InstallByReferenceRequest {

    /**
     * The deployment reference ID assigned by AI ConneX.
     * Example: {@code "DEPLOY-001"}.
     */
    @NotBlank(message = "deploymentRefId must not be blank")
    private String deploymentRefId;
}
