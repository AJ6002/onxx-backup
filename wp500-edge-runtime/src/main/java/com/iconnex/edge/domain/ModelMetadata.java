package com.iconnex.edge.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModelMetadata {
    private String modelName;
    private String format; // e.g., "ONNX"
    private List<String> inputNames;
    private List<String> outputNames;
    private Map<String, String> properties;
}
