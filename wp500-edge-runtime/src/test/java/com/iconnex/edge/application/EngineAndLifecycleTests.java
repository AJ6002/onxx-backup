package com.iconnex.edge.application;

import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.ModelVersion;
import com.iconnex.edge.domain.PredictionResult;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.infrastructure.InferenceEngine;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class EngineAndLifecycleTests {

    @Autowired
    private InferenceEngine inferenceEngine;

    @Autowired
    private ActiveModelManager activeModelManager;

    @Autowired
    private ModelDeploymentService modelDeploymentService;

    @Test
    public void testOnnxInferenceEngineExecution() throws IOException {
        Path modelPath = Paths.get("x:/TAS/onxx/packages/motor-power-v1/model.onnx");
        assertTrue(modelPath.toFile().exists(), "ONNX model file must exist for testing");

        // 1. Load model
        inferenceEngine.loadModel(modelPath);

        // 2. Build sample input features
        Map<String, Float> inputs = new HashMap<>();
        inputs.put("ambient_temperature_c", 25.0f);
        inputs.put("motor_temperature_c", 60.0f);
        inputs.put("motor_speed_rpm", 1500.0f);
        inputs.put("motor_voltage_v", 415.0f);
        inputs.put("motor_current_a", 10.0f);
        inputs.put("motor_load_percent", 75.0f);

        // 3. Execute
        PredictionResult result = inferenceEngine.execute(inputs, java.util.List.of(
            "ambient_temperature_c",
            "motor_temperature_c",
            "motor_speed_rpm",
            "motor_voltage_v",
            "motor_current_a",
            "motor_load_percent"
        ));
        assertNotNull(result);
        assertTrue(result.getInferenceLatencyMs() >= 0);
        assertNotNull(result.getPredictions());
        assertFalse(result.getPredictions().isEmpty());

        logPredictions(result.getPredictions());

        // 4. Unload model
        inferenceEngine.unloadModel();
    }

    @Test
    public void testActiveModelManagerLifecycle() throws IOException {
        Path modelPath = Paths.get("x:/TAS/onxx/packages/motor-power-v1/model.onnx");

        // Prepare package details
        ModelVersion v1 = ModelVersion.builder()
                .packageId("motor-power-v1")
                .packageVersion("1.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-v1")
                .build();

        EdgePackage package1 = EdgePackage.builder()
                .version(v1)
                .extractionPath(Paths.get("x:/TAS/onxx/packages/motor-power-v1"))
                .active(false)
                .build();

        // Initial state
        activeModelManager.unloadModel(inferenceEngine);
        assertEquals(RuntimeState.UNREGISTERED, activeModelManager.getRuntimeState());

        // Load Package 1
        activeModelManager.loadModel(package1, modelPath, inferenceEngine);
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertEquals(package1, activeModelManager.getActivePackage());
        assertNull(activeModelManager.getPreviousPackage());

        // Load Package 2 (Simulation)
        ModelVersion v2 = ModelVersion.builder()
                .packageId("motor-power-v2")
                .packageVersion("2.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-v2")
                .build();

        EdgePackage package2 = EdgePackage.builder()
                .version(v2)
                .extractionPath(Paths.get("x:/TAS/onxx/packages/motor-power-v1"))
                .active(false)
                .build();

        activeModelManager.loadModel(package2, modelPath, inferenceEngine);
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertEquals(package2, activeModelManager.getActivePackage());
        assertEquals(package1, activeModelManager.getPreviousPackage());

        // Trigger rollback
        activeModelManager.deploymentLock.lock();
        try {
            activeModelManager.rollback(inferenceEngine, modelPath);
        } finally {
            activeModelManager.deploymentLock.unlock();
        }
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertEquals(package1, activeModelManager.getActivePackage());
        assertNull(activeModelManager.getPreviousPackage());

        // Clean up
        activeModelManager.unloadModel(inferenceEngine);
        assertEquals(RuntimeState.UNREGISTERED, activeModelManager.getRuntimeState());
    }

    @Test
    public void testDeploymentServiceLifecycle() throws IOException {
        Path extractionDir = Paths.get("x:/TAS/onxx/packages/motor-power-v1");
        
        // Deploy valid package
        assertDoesNotThrow(() -> modelDeploymentService.deployPackage(extractionDir, "test-checksum"));
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertNotNull(activeModelManager.getActivePackage());

        // Clean up
        activeModelManager.unloadModel(inferenceEngine);
    }

    private void logPredictions(Map<String, Float> predictions) {
        predictions.forEach((k, v) -> System.out.println("Output Name: " + k + ", Predicted Value: " + v));
    }

    @Test
    public void testNewTransitionsAllowed() {
        // Reset to a known neutral state
        activeModelManager.setRuntimeState(RuntimeState.UNREGISTERED);
        activeModelManager.setRuntimeState(RuntimeState.ACTIVE);
        assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.DOWNLOADING));

        activeModelManager.setRuntimeState(RuntimeState.UNREGISTERED);
        activeModelManager.setRuntimeState(RuntimeState.ACTIVE);
        activeModelManager.setRuntimeState(RuntimeState.ROLLBACK_ACTIVE);
        assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.DOWNLOADING));

        activeModelManager.setRuntimeState(RuntimeState.UNREGISTERED);
        activeModelManager.setRuntimeState(RuntimeState.ACTIVE);
        assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.DRAINING));
        assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.UNLOADING));
        assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.LOADING));
        assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.WARMUP));
        assertDoesNotThrow(() -> activeModelManager.setRuntimeState(RuntimeState.ACTIVE));
        // Restore for other tests
        activeModelManager.setRuntimeState(RuntimeState.UNREGISTERED);
    }
}

