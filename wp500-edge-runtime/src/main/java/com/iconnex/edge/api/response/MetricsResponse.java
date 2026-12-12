package com.iconnex.edge.api.response;

import com.iconnex.edge.domain.RuntimeState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetricsResponse {
    
    private String activeModelId;
    private RuntimeState runtimeState;
    private boolean modelLoaded;
    
    private long inferenceHits;
    private long inferenceSuccess;
    private long inferenceFailed;
    private double avgInferenceLatencyMs;
    
    private long installHits;
    private long installSuccess;
    private long installFailed;
    
    private long healthHits;
    
    private List<String> recentEvents;

    // Rich Diagnostics
    private long freePhysicalMemoryMb;
    private long totalPhysicalMemoryMb;
    private long freeJvmMemoryMb;
    private long totalJvmMemoryMb;
    private long maxJvmMemoryMb;
    private boolean jniSessionActive;
}
