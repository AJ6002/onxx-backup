package com.iconnex.edge.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.api.request.InstallByReferenceRequest;
import com.iconnex.edge.application.ActiveModelManager;
import com.iconnex.edge.application.DeploymentService;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.infrastructure.InferenceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for {@code POST /api/v1/deployments/install}.
 *
 * <p>Verifies the AI ConneX-driven install endpoint per the spec:
 * <ul>
 *   <li>Returns {@code 202 Accepted} and triggers {@link DeploymentService#resolveAndInstall}
 *       asynchronously when a valid {@code deploymentRefId} is provided.</li>
 *   <li>Returns {@code 409 Conflict} when an installation is already in progress.</li>
 *   <li>Returns {@code 400 Bad Request} for blank or missing {@code deploymentRefId}.</li>
 * </ul>
 *
 * <p>Spec reference: {@code specs/model-installation-api/spec.md}
 */
@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
public class DeploymentInstallApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private ActiveModelManager activeModelManager;

    @Autowired
    private InferenceEngine inferenceEngine;

    @MockBean
    private com.iconnex.edge.application.StartupService startupService;

    /** Mock out DeploymentService so no real HTTP call to mock-control-plane is made. */
    @MockBean
    private DeploymentService deploymentService;

    @BeforeEach
    public void setup() {
        when(activeModelManager.getRuntimeState()).thenReturn(RuntimeState.UNREGISTERED);
    }

    @AfterEach
    public void tearDown() {
    }

    // ── Happy path ────────────────────────────────────────────────────────────

    /**
     * WHEN a client sends POST /api/v1/deployments/install with a valid deploymentRefId
     * THEN the system SHALL return HTTP 202 Accepted and invoke the install pipeline.
     */
    @Test
    public void testDeploymentInstallAccepted() throws Exception {
        doNothing().when(deploymentService).resolveAndInstall(anyString());

        InstallByReferenceRequest request = new InstallByReferenceRequest();
        request.setDeploymentRefId("DEPLOY-001");

        mockMvc.perform(post("/api/v1/deployments/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isAccepted());

        // Async thread should have called resolveAndInstall within 2 seconds
        verify(deploymentService, timeout(2000).times(1)).resolveAndInstall("DEPLOY-001");
    }

    // ── Conflict (active deployment in progress) ──────────────────────────────

    /**
     * WHEN an installation is already in progress (state = DOWNLOADING)
     * THEN the system SHALL reject the request with HTTP 409 Conflict.
     */
    @Test
    public void testDeploymentInstallConflictWhenDownloading() throws Exception {
        when(activeModelManager.getRuntimeState()).thenReturn(RuntimeState.DOWNLOADING);

        InstallByReferenceRequest request = new InstallByReferenceRequest();
        request.setDeploymentRefId("DEPLOY-001");

        mockMvc.perform(post("/api/v1/deployments/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict());

        verify(deploymentService, never()).resolveAndInstall(anyString());
    }

    /**
     * WHEN an installation is already in progress (state = VALIDATING)
     * THEN the system SHALL reject with HTTP 409 Conflict.
     */
    @Test
    public void testDeploymentInstallConflictWhenValidating() throws Exception {
        when(activeModelManager.getRuntimeState()).thenReturn(RuntimeState.VALIDATING);

        InstallByReferenceRequest request = new InstallByReferenceRequest();
        request.setDeploymentRefId("DEPLOY-001");

        mockMvc.perform(post("/api/v1/deployments/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict());

        verify(deploymentService, never()).resolveAndInstall(anyString());
    }

    /**
     * WHEN an installation is already in progress (state = DEPLOYING)
     * THEN the system SHALL reject with HTTP 409 Conflict.
     */
    @Test
    public void testDeploymentInstallConflictWhenDeploying() throws Exception {
        when(activeModelManager.getRuntimeState()).thenReturn(RuntimeState.DEPLOYING);

        InstallByReferenceRequest request = new InstallByReferenceRequest();
        request.setDeploymentRefId("DEPLOY-001");

        mockMvc.perform(post("/api/v1/deployments/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict());

        verify(deploymentService, never()).resolveAndInstall(anyString());
    }

    // ── Validation failures ───────────────────────────────────────────────────

    /**
     * WHEN the deploymentRefId is blank
     * THEN the system SHALL return HTTP 400 Bad Request.
     */
    @Test
    public void testDeploymentInstallBlankRefId() throws Exception {
        InstallByReferenceRequest request = new InstallByReferenceRequest();
        request.setDeploymentRefId(""); // blank

        mockMvc.perform(post("/api/v1/deployments/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());

        verify(deploymentService, never()).resolveAndInstall(anyString());
    }

    /**
     * WHEN the request body is missing deploymentRefId entirely
     * THEN the system SHALL return HTTP 400 Bad Request.
     */
    @Test
    public void testDeploymentInstallMissingBody() throws Exception {
        mockMvc.perform(post("/api/v1/deployments/install")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
                .andExpect(status().isBadRequest());

        verify(deploymentService, never()).resolveAndInstall(anyString());
    }
}
