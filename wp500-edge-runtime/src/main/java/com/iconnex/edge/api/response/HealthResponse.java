package com.iconnex.edge.api.response;

import com.iconnex.edge.domain.RuntimeState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HealthResponse {
    private String status; // Service health status (e.g., "UP")
    private String version; // Runtime service version
    private String activeModel; // Identifier of the active model package
    private boolean modelLoaded; // Status of model loading in ONNX engine
    private RuntimeState runtimeState; // Runtime lifecycle state of the model

    // Rich Diagnostics
    private long freePhysicalMemoryMb;
    private long totalPhysicalMemoryMb;
    private long freeJvmMemoryMb;
    private long totalJvmMemoryMb;
    private long maxJvmMemoryMb;
    private boolean jniSessionActive;
}
