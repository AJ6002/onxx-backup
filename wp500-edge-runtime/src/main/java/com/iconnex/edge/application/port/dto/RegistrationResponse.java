package com.iconnex.edge.application.port.dto;

import lombok.Data;

/**
 * Registration response from AI ConneX containing the assigned edge runtime identity.
 *
 * <h3>Schema version: v1</h3>
 */
@Data
public class RegistrationResponse {

    private String edgeRuntimeId;  // assigned ID, e.g. "EDGE-A1B2C3D4"
    private boolean accepted;
    private String requestId;      // correlation ID echoed from AI ConneX
    private String schemaVersion;
}
