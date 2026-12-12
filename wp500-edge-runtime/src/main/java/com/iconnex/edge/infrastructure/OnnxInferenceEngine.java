package com.iconnex.edge.infrastructure;

import ai.onnxruntime.*;
import com.iconnex.edge.domain.PredictionResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

@Component
@Slf4j
public class OnnxInferenceEngine implements InferenceEngine, AutoCloseable {

    private OrtEnvironment env;
    private OrtSession session;

    private final java.util.concurrent.locks.ReentrantReadWriteLock rwLock = new java.util.concurrent.locks.ReentrantReadWriteLock();

    @Override
    public void loadModel(Path modelPath) throws IOException {
        rwLock.writeLock().lock();
        try {
            log.info("Loading ONNX model from: {}", modelPath);
            unloadModelInternal(); // Ensure previous session is closed

            try {
                env = OrtEnvironment.getEnvironment();
                OrtSession.SessionOptions options = new OrtSession.SessionOptions();
                // Optimize for low-memory embedded devices (WP500)
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
                options.setIntraOpNumThreads(1);
                options.setInterOpNumThreads(1);
                options.addConfigEntry("session.enable_cpu_mem_arena", "0"); // Disable allocator caching

                session = env.createSession(modelPath.toAbsolutePath().toString(), options);
                log.info("ONNX model loaded successfully. Inputs: {}, Outputs: {}", 
                         session.getInputNames(), session.getOutputNames());
            } catch (OrtException e) {
                log.error("Failed to initialize ONNX session", e);
                unloadModelInternal();
                throw new IOException("Failed to initialize ONNX session", e);
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    @Override
    public PredictionResult execute(Map<String, Float> inputs, java.util.List<String> orderedFeatures) throws IOException {
        rwLock.readLock().lock();
        Map<String, OnnxTensor> inputTensors = null;
        try {
            if (session == null) {
                throw new IllegalStateException("No active model is loaded in the inference engine");
            }

            long startTime = System.currentTimeMillis();
            inputTensors = prepareInputs(inputs, orderedFeatures);
            try (OrtSession.Result results = session.run(inputTensors)) {
                long latency = System.currentTimeMillis() - startTime;

                Map<String, Float> predictions = new HashMap<>();
                for (Map.Entry<String, OnnxValue> entry : results) {
                    String outputName = entry.getKey();
                    OnnxValue value = entry.getValue();

                    if (value instanceof OnnxTensor) {
                        OnnxTensor tensor = (OnnxTensor) value;
                        Object rawValue = tensor.getValue();

                        if (rawValue instanceof float[][]) {
                            float[][] floatArr = (float[][]) rawValue;
                            if (floatArr.length > 0) {
                                predictions.put(outputName, floatArr[0][0]);
                                for (int i = 0; i < floatArr[0].length; i++) {
                                    predictions.put(outputName + "[" + i + "]", floatArr[0][i]);
                                }
                            }
                        } else if (rawValue instanceof float[]) {
                            float[] floatArr = (float[]) rawValue;
                            if (floatArr.length > 0) {
                                predictions.put(outputName, floatArr[0]);
                                for (int i = 0; i < floatArr.length; i++) {
                                    predictions.put(outputName + "[" + i + "]", floatArr[i]);
                                }
                            }
                        } else if (rawValue instanceof long[][]) {
                            long[][] longArr = (long[][]) rawValue;
                            if (longArr.length > 0) {
                                predictions.put(outputName, (float) longArr[0][0]);
                                for (int i = 0; i < longArr[0].length; i++) {
                                    predictions.put(outputName + "[" + i + "]", (float) longArr[0][i]);
                                }
                            }
                        } else if (rawValue instanceof long[]) {
                            long[] longArr = (long[]) rawValue;
                            if (longArr.length > 0) {
                                predictions.put(outputName, (float) longArr[0]);
                                for (int i = 0; i < longArr.length; i++) {
                                    predictions.put(outputName + "[" + i + "]", (float) longArr[i]);
                                }
                            }
                        } else if (rawValue instanceof Float) {
                            predictions.put(outputName, (Float) rawValue);
                            predictions.put(outputName + "[0]", (Float) rawValue);
                        } else if (rawValue instanceof Long) {
                            float val = ((Long) rawValue).floatValue();
                            predictions.put(outputName, val);
                            predictions.put(outputName + "[0]", val);
                        } else {
                            log.warn("Unknown tensor output type: {}", rawValue.getClass());
                        }
                    }
                }

                return PredictionResult.builder()
                        .predictions(predictions)
                        .inferenceLatencyMs(latency)
                        .build();
            }
        } catch (OrtException e) {
            log.error("ONNX inference execution failed", e);
            throw new IOException("ONNX inference failed", e);
        } finally {
            // Clean up input tensors in a guaranteed finally block to prevent native C++ memory leaks
            if (inputTensors != null) {
                for (OnnxTensor tensor : inputTensors.values()) {
                    try {
                        tensor.close();
                    } catch (Exception e) {
                        log.error("Failed to close native input tensor", e);
                    }
                }
            }
            rwLock.readLock().unlock();
        }
    }

    @Override
    public void unloadModel() {
        rwLock.writeLock().lock();
        try {
            unloadModelInternal();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void unloadModelInternal() {
        if (session != null) {
            try {
                session.close();
                log.info("Closed ONNX session");
            } catch (Exception e) {
                log.error("Error closing ONNX session", e);
            }
            session = null;
        }
        if (env != null) {
            try {
                env.close();
                log.info("Closed ONNX environment");
            } catch (Exception e) {
                log.error("Error closing ONNX environment", e);
            }
            env = null;
        }
        // Force garbage collection of native off-heap allocations immediately
        System.gc();
    }

    @Override
    public boolean isLoaded() {
        rwLock.readLock().lock();
        try {
            return session != null;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    @Override
    public void close() {
        unloadModel();
    }

    private Map<String, OnnxTensor> prepareInputs(Map<String, Float> inputs, java.util.List<String> orderedFeatures) throws OrtException {
        Map<String, OnnxTensor> inputTensors = new HashMap<>();
        Map<String, NodeInfo> inputInfo = session.getInputInfo();

        if (inputInfo.size() == 1) {
            // Case 1: Single combined feature vector tensor input, e.g. [1, N]
            String inputName = inputInfo.keySet().iterator().next();

            float[][] values = new float[1][orderedFeatures.size()];
            for (int i = 0; i < orderedFeatures.size(); i++) {
                values[0][i] = inputs.getOrDefault(orderedFeatures.get(i), 0.0f);
            }

            OnnxTensor tensor = OnnxTensor.createTensor(env, values);
            inputTensors.put(inputName, tensor);
        } else {
            // Case 2: Named individual tensor inputs, e.g. inputName -> [1, 1]
            for (String inputName : inputInfo.keySet()) {
                Float value = inputs.getOrDefault(inputName, 0.0f);
                float[][] values = new float[][]{{value}};
                OnnxTensor tensor = OnnxTensor.createTensor(env, values);
                inputTensors.put(inputName, tensor);
            }
        }

        return inputTensors;
    }
}
