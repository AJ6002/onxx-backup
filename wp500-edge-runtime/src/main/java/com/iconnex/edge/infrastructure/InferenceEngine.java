package com.iconnex.edge.infrastructure;

import com.iconnex.edge.domain.PredictionResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public interface InferenceEngine {
    /**
     * Loads a model from the local model file path.
     *
     * @param modelPath Path to the local model (e.g., .onnx file).
     * @throws IOException If the model failed to load.
     */
    void loadModel(Path modelPath) throws IOException;

    /**
     * Executes inference on the model using the provided input features.
     *
     * @param inputs Map of feature name to feature value.
     * @param orderedFeatures Ordered list of feature names matching the input tensor.
     * @return PredictionResult containing output predictions and execution latency.
     * @throws IOException If inference execution fails.
     */
    PredictionResult execute(Map<String, Float> inputs, List<String> orderedFeatures) throws IOException;

    /**
     * Unloads the loaded model and releases native resources.
     */
    void unloadModel();

    /**
     * Checks if a model JNI session is currently loaded.
     *
     * @return true if loaded, false otherwise.
     */
    boolean isLoaded();
}
