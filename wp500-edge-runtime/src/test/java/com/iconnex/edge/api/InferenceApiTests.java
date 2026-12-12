package com.iconnex.edge.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.api.request.PredictionRequest;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.ModelDeploymentService;
import com.iconnex.edge.domain.RuntimeState;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
public class InferenceApiTests {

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

    @org.springframework.boot.test.mock.mockito.MockBean
    private com.iconnex.edge.application.StartupService startupService;

    private final Path testPackageDir = Paths.get("x:/TAS/onxx/packages/motor-power-v1");

    @BeforeEach
    public void setup() throws Exception {
        // Ensure clean state and load the test model package
        activeModelManager.unloadModel(inferenceEngine);
        modelDeploymentService.deployPackage(testPackageDir, "mock-checksum-sprint-5");
    }

    @AfterEach
    public void tearDown() {
        activeModelManager.unloadModel(inferenceEngine);
    }

    @Test
    public void testSuccessfulInference() throws Exception {
        // 1. Prepare valid payload mapping tags (as defined in io-map.json) to values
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

        // 2. Perform POST request
        mockMvc.perform(post("/api/v1/inference")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outputs['AI_Motor_Power_Output']").exists())
                .andExpect(jsonPath("$.latencyMs").value(org.hamcrest.Matchers.greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.modelVersion").value("1.0.0"));
    }

    @Test
    public void testInferenceFailureMissingTag() throws Exception {
        // Prepare invalid payload missing 'Test_Reg_3'
        Map<String, Object> inputs = new HashMap<>();
        inputs.put("Test_Reg_1", 25.0f);
        inputs.put("Test_Reg_2", 60.0f);
        // inputs.put("Test_Reg_3", 1500.0f); // Missing
        inputs.put("Test_Reg_4", 415.0f);
        inputs.put("Test_Reg_5", 10.0f);
        inputs.put("Test_Reg_6", 75.0f);

        PredictionRequest request = PredictionRequest.builder()
                .deviceId("WP500-001")
                .timestamp("2026-07-01T12:00:00Z")
                .tags(inputs)
                .build();

        // Perform request and verify 400 Bad Request error response mapping
        mockMvc.perform(post("/api/v1/inference")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Missing required tags"))
                .andExpect(jsonPath("$.missing[0]").value("Test_Reg_3"));
    }

    @Test
    public void testInferenceFailureNoActiveModel() throws Exception {
        // Unload model session
        activeModelManager.unloadModel(inferenceEngine);
        assertEquals(RuntimeState.UNREGISTERED, activeModelManager.getRuntimeState());

        // Prepare some valid payload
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

        // Perform request and verify 503 Service Unavailable or 500 error depending on active state check
        // If state is UNREGISTERED (not ACTIVE), it should return HTTP 503 Service Unavailable
        mockMvc.perform(post("/api/v1/inference")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    public void testInferenceRejectedWhenDraining() throws Exception {
        // Transition directly to DRAINING (simulates a model-switch mid-request window)
        activeModelManager.setRuntimeState(RuntimeState.DRAINING);

        Map<String, Object> inputs = new HashMap<>();
        inputs.put("Test_Reg_1", 25.0f);

        PredictionRequest request = PredictionRequest.builder()
                .deviceId("test-device")
                .timestamp("2026-07-02T12:00:00Z")
                .tags(inputs)
                .build();

        // DRAINING must cause HTTP 503 — no inference permitted during model eviction
        mockMvc.perform(post("/api/v1/inference")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isServiceUnavailable());

        // Restore to UNREGISTERED for tearDown to work cleanly
        activeModelManager.setRuntimeState(RuntimeState.UNREGISTERED);
    }
}

