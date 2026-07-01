package com.iconnex.edge.domain;

import com.iconnex.edge.configuration.IoMap;
import lombok.Value;
import java.util.List;

@Value
public class ModelDescriptor {
    String modelId;
    List<IoMap.InputMapping> inputs;
    List<IoMap.OutputMapping> outputs;

    public static ModelDescriptor from(String modelId, IoMap ioMap) {
        return new ModelDescriptor(modelId, ioMap.getInputs(), ioMap.getOutputs());
    }
}
