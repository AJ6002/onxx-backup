package com.iconnex.edge.application;

import com.iconnex.edge.domain.PredictionResult;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.infrastructure.InferenceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class GenericRuntimeValidationTests {

    @Autowired
    private ActiveModelManager activeModelManager;

    @Autowired
    private ModelDeploymentService modelDeploymentService;

    @Autowired
    private InferenceService inferenceService;

    @Autowired
    private InferenceEngine inferenceEngine;

    private final Path regressionPackageDir = Paths.get("x:/TAS/onxx/packages/motor-power-v1");
    private final Path anomalyPackageDir = Paths.get("x:/TAS/onxx/packages/anomaly-detection-v1");

    @AfterEach
    public void tearDown() {
        activeModelManager.unloadModel(inferenceEngine);
    }

    private void copyDirectory(Path source, Path target) throws IOException {
        try (Stream<Path> stream = Files.walk(source)) {
            stream.forEach(p -> {
                try {
                    Path dest = target.resolve(source.relativize(p));
                    if (Files.isDirectory(p)) {
                        if (!Files.exists(dest)) {
                            Files.createDirectories(dest);
                        }
                    } else {
                        Files.copy(p, dest, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }

    @Test
    public void testRegressionModelDeploymentAndInference(@TempDir Path tempDir) throws Exception {
        Path targetDir = tempDir.resolve("motor-power-v1");
        copyDirectory(regressionPackageDir, targetDir);

        // 1. Deploy the regression package from isolation directory
        assertDoesNotThrow(() -> modelDeploymentService.deployPackage(targetDir, "mock-checksum-reg"));
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertEquals("motor-power-v1", activeModelManager.getActivePackage().getVersion().getPackageId());

        // 2. Prepare inputs matching io-map.json
        Map<String, Object> inputs = new HashMap<>();
        inputs.put("Test_Reg_1", 25.0f);
        inputs.put("Test_Reg_2", 60.0f);
        inputs.put("Test_Reg_3", 1500.0f);
        inputs.put("Test_Reg_4", 415.0f);
        inputs.put("Test_Reg_5", 10.0f);
        inputs.put("Test_Reg_6", 75.0f);

        // 3. Perform inference
        PredictionResult result = inferenceService.performInference("motor-power-v1", inputs);

        // 4. Verify regression output target is mapped
        assertNotNull(result);
        assertTrue(result.getPredictions().containsKey("AI_Motor_Power_Output"));
        Float predictedPower = result.getPredictions().get("AI_Motor_Power_Output");
        assertNotNull(predictedPower);
        assertTrue(predictedPower > 0, "Regression should output positive motor power");
        System.out.println("Regression predicted motor power: " + predictedPower + " W");
    }

    @Test
    public void testAnomalyDetectionModelDeploymentAndInference(@TempDir Path tempDir) throws Exception {
        Path targetDir = tempDir.resolve("anomaly-detection-v1");
        copyDirectory(anomalyPackageDir, targetDir);

        // 1. Deploy the anomaly detection package from isolation directory
        assertDoesNotThrow(() -> modelDeploymentService.deployPackage(targetDir, "mock-checksum-anomaly"));
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertEquals("anomaly-detection-v1", activeModelManager.getActivePackage().getVersion().getPackageId());

        // 2. Prepare inputs matching anomaly io-map.json (requires Test_Reg_1 mapping to feature X)
        Map<String, Object> normalInputs = new HashMap<>();
        normalInputs.put("Test_Reg_1", 70.0f); // Normal temperature around 70C

        // 3. Run inference on normal input
        PredictionResult normalResult = inferenceService.performInference("anomaly-detection-v1", normalInputs);
        assertNotNull(normalResult);

        // 4. Verify outputs are mapped to targets (Anomaly_Label, Anomaly_Score)
        assertTrue(normalResult.getPredictions().containsKey("Anomaly_Label"));
        assertTrue(normalResult.getPredictions().containsKey("Anomaly_Score"));

        Float normalLabel = normalResult.getPredictions().get("Anomaly_Label");
        Float normalScore = normalResult.getPredictions().get("Anomaly_Score");
        System.out.println("Normal prediction label: " + normalLabel + ", score: " + normalScore);
        assertEquals(1.0f, normalLabel, "IsolationForest should predict 1.0f (inlier/normal) for 70C");

        // 5. Run inference on anomalous input
        Map<String, Object> anomalyInputs = new HashMap<>();
        anomalyInputs.put("Test_Reg_1", 120.0f); // Extreme temperature (anomalous)

        PredictionResult anomalyResult = inferenceService.performInference("anomaly-detection-v1", anomalyInputs);
        Float anomalyLabel = anomalyResult.getPredictions().get("Anomaly_Label");
        Float anomalyScore = anomalyResult.getPredictions().get("Anomaly_Score");
        System.out.println("Anomaly prediction label: " + anomalyLabel + ", score: " + anomalyScore);
        assertEquals(-1.0f, anomalyLabel, "IsolationForest should predict -1.0f (outlier/anomaly) for 120C");
    }
}
