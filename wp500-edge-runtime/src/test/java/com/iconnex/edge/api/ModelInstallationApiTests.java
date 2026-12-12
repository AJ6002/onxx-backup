package com.iconnex.edge.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.api.request.LoadModelRequest;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.PackageInstallationService;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.ModelVersion;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.infrastructure.InferenceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Paths;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
public class ModelInstallationApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ActiveModelManager activeModelManager;

    @Autowired
    private InferenceEngine inferenceEngine;

    @MockBean
    private PackageInstallationService packageInstallationService;

    @MockBean
    private com.iconnex.edge.application.StartupService startupService;

    @BeforeEach
    public void setup() {
        activeModelManager.unloadModel(inferenceEngine);
    }

    @AfterEach
    public void tearDown() {
        activeModelManager.unloadModel(inferenceEngine);
    }

    @Test
    public void testGetCurrentModelNotFound() throws Exception {
        mockMvc.perform(get("/api/v1/models/current"))
                .andExpect(status().isNotFound());
    }

    @Test
    public void testGetCurrentModelSuccess() throws Exception {
        // Set mock active package in ActiveModelManager
        ModelVersion version = ModelVersion.builder()
                .packageId("test-package")
                .packageVersion("1.2.3")
                .modelVersionId("test_model.onnx")
                .checksum("checksum123")
                .build();

        EdgePackage pkg = EdgePackage.builder()
                .version(version)
                .extractionPath(Paths.get("x:/dummy"))
                .active(true)
                .build();

        activeModelManager.loadModel(pkg, Paths.get("x:/dummy/test_model.onnx"), new InferenceEngine() {
            @Override
            public void loadModel(java.nio.file.Path modelPath) {}
            @Override
            public com.iconnex.edge.domain.PredictionResult execute(java.util.Map<String, Float> inputs, java.util.List<String> orderedFeatures) {
                return null;
            }
            @Override
            public void unloadModel() {}
            @Override
            public boolean isLoaded() {
                return true;
            }
        });

        mockMvc.perform(get("/api/v1/models/current"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packageId").value("test-package"))
                .andExpect(jsonPath("$.version").value("1.2.3"))
                .andExpect(jsonPath("$.modelFile").value("test_model.onnx"))
                .andExpect(jsonPath("$.runtimeState").value("ACTIVE"))
                .andExpect(jsonPath("$.loaded").value(true));
    }

    @Test
    public void testInstallModelSuccess() throws Exception {
        doNothing().when(packageInstallationService).installPackage(anyString(), anyString());

        LoadModelRequest request = LoadModelRequest.builder()
                .downloadUrl("http://example.com/model.zip")
                .checksum("hash123")
                .build();

        mockMvc.perform(post("/api/v1/models/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isAccepted());

        // Wait brief moment for async thread to spin up and invoke the service
        verify(packageInstallationService, timeout(1000).times(1)).installPackage("http://example.com/model.zip", "hash123");
    }

    @Test
    public void testInstallModelValidationFailure() throws Exception {
        LoadModelRequest request = LoadModelRequest.builder()
                .downloadUrl("") // blank URL
                .checksum("hash123")
                .build();

        mockMvc.perform(post("/api/v1/models/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.error.message").value(org.hamcrest.Matchers.containsString("downloadUrl: Download URL cannot be blank")));
    }

    @Test
    public void testInstallModelConflict() throws Exception {
        // Set state to DOWNLOADING
        activeModelManager.setRuntimeState(RuntimeState.DOWNLOADING);

        LoadModelRequest request = LoadModelRequest.builder()
                .downloadUrl("http://example.com/model.zip")
                .checksum("hash123")
                .build();

        mockMvc.perform(post("/api/v1/models/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict());

        // Verify it was never called
        verify(packageInstallationService, never()).installPackage(anyString(), anyString());
    }
}
