package com.iconnex.edge.api.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PredictionResponse {
    private Map<String, Float> inputs;
    private Map<String, Float> outputs;
    private long latencyMs;
    private String modelVersion;
}
