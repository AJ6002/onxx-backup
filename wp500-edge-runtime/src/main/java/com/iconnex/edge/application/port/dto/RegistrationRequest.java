package com.iconnex.edge.application.port.dto;

import lombok.Builder;
import lombok.Data;

import java.util.Map;

/**
 * Registration request sent by the WP500 runtime on first boot.
 *
 * <p>Advertises device identity and hardware capabilities so that AI ConneX
 * can make intelligent deployment decisions (Recommendation #12 — capability-based registration).
 *
 * <h3>Schema version: v1</h3>
 */
@Data
@Builder
public class RegistrationRequest {

    private String schemaVersion;     // always "v1"

    // — Device identity
    private String deviceSerial;      // e.g. "WP500-SN-12345"
    private String hardwareModel;     // e.g. "WP500"
    private String arch;              // e.g. "aarch64"
    private String osVersion;         // e.g. "Ubuntu 22.04.3 LTS"

    // — Runtime versions
    private String javaVersion;       // e.g. "21.0.10"
    private String onnxRuntimeVersion;// e.g. "1.18.0"
    private String runtimeVersion;    // e.g. "1.0.0"

    // — Hardware capabilities (Recommendation #12)
    private Map<String, Object> capabilities;
    // Example: { "opset": 18, "memoryMb": 4096, "storageMb": 16000, "gpuSupport": false }
}
