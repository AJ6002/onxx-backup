package com.iconnex.edge.application.port.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InferenceResultRequest {
    private String deviceId;
    private String modelId;
    private String version;
    private String timestamp;
    private Map<String, Float> inputs;
    private Map<String, Float> prediction;
    private long latencyMs;
}
