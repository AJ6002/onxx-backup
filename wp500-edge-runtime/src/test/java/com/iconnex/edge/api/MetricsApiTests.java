package com.iconnex.edge.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.api.request.PredictionRequest;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.ModelDeploymentService;
import com.iconnex.edge.application.MetricsTracker;
import com.iconnex.edge.infrastructure.InferenceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
public class MetricsApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ActiveModelManager activeModelManager;

    @Autowired
    private ModelDeploymentService modelDeploymentService;

    @Autowired
    private InferenceEngine inferenceEngine;

    @Autowired
    private MetricsTracker metricsTracker;

    @org.springframework.boot.test.mock.mockito.MockBean
    private com.iconnex.edge.application.StartupService startupService;

    private final Path testPackageDir = Paths.get("x:/TAS/onxx/packages/motor-power-v1");

    @BeforeEach
    public void setup() throws Exception {
        activeModelManager.unloadModel(inferenceEngine);
        modelDeploymentService.deployPackage(testPackageDir, "mock-checksum-metrics-test");
    }

    @AfterEach
    public void tearDown() {
        activeModelManager.unloadModel(inferenceEngine);
    }

    @Test
    public void testMetricsTrackingFlow() throws Exception {
        // 1. Get initial metrics and check format
        mockMvc.perform(get("/api/v1/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runtimeState").value("ACTIVE"))
                .andExpect(jsonPath("$.inferenceHits").exists())
                .andExpect(jsonPath("$.healthHits").exists());

        long initialInferenceHits = metricsTracker.getInferenceHits();
        long initialInferenceSuccess = metricsTracker.getInferenceSuccess();
        long initialHealthHits = metricsTracker.getHealthHits();

        // 2. Perform a Health API Hit
        mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk());

        // Check health metrics incremented
        mockMvc.perform(get("/api/v1/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthHits").value(initialHealthHits + 1));

        // 3. Perform an Inference API Hit
        Map<String, Object> inputs = new HashMap<>();
        inputs.put("Test_Reg_1", 25.0f);
        inputs.put("Test_Reg_2", 60.0f);
        inputs.put("Test_Reg_3", 1500.0f);
        inputs.put("Test_Reg_4", 415.0f);
        inputs.put("Test_Reg_5", 10.0f);
        inputs.put("Test_Reg_6", 75.0f);

        PredictionRequest request = PredictionRequest.builder()
                .deviceId("WP500-001")
                .timestamp("2026-07-01T12:00:00Z")
                .tags(inputs)
                .build();

        mockMvc.perform(post("/api/v1/inference")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        // 4. Verify Inference Counters and Events are updated in metrics
        mockMvc.perform(get("/api/v1/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inferenceHits").value(initialInferenceHits + 1))
                .andExpect(jsonPath("$.inferenceSuccess").value(initialInferenceSuccess + 1))
                .andExpect(jsonPath("$.avgInferenceLatencyMs").value(greaterThanOrEqualTo(0.0)))
                .andExpect(jsonPath("$.recentEvents").value(hasSize(greaterThanOrEqualTo(1))));
    }
}
