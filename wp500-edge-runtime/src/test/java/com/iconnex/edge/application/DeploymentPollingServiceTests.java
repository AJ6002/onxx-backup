package com.iconnex.edge.application;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.domain.RuntimeState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

import static org.mockito.Mockito.*;

public class DeploymentPollingServiceTests {

    private AiConnexClient             mockAiConnexClient;
    private RuntimeRegistrationService mockRuntimeRegistrationService;
    private DeploymentService          mockDeploymentService;
    private ActiveModelManager         mockActiveModelManager;
    private DeploymentPollingService   pollingService;

    @BeforeEach
    public void setup() {
        mockAiConnexClient             = mock(AiConnexClient.class);
        mockRuntimeRegistrationService = mock(RuntimeRegistrationService.class);
        mockDeploymentService          = mock(DeploymentService.class);
        mockActiveModelManager         = mock(ActiveModelManager.class);

        when(mockActiveModelManager.getRuntimeState()).thenReturn(RuntimeState.IDLE);

        pollingService = new DeploymentPollingService(
                mockAiConnexClient,
                mockRuntimeRegistrationService,
                mockDeploymentService,
                mockActiveModelManager
        );
    }

    @Test
    public void testPollingSkippedWhenUnregistered() {
        // Arrange
        when(mockRuntimeRegistrationService.isRegistered()).thenReturn(false);

        // Act
        pollingService.pollPendingDeployments();

        // Assert
        verify(mockAiConnexClient, never()).getPendingDeployments(anyString());
    }

    @Test
    public void testPollingNoPending() {
        // Arrange
        when(mockRuntimeRegistrationService.isRegistered()).thenReturn(true);
        when(mockRuntimeRegistrationService.getEdgeRuntimeId()).thenReturn("EDGE-TEST-001");
        when(mockAiConnexClient.getPendingDeployments("EDGE-TEST-001")).thenReturn(Collections.emptyList());

        // Act
        pollingService.pollPendingDeployments();

        // Assert
        verify(mockAiConnexClient, times(1)).getPendingDeployments("EDGE-TEST-001");
        verifyNoInteractions(mockDeploymentService);
    }

    @Test
    public void testPollingWithPendingTrigger() throws Exception {
        // Arrange
        when(mockRuntimeRegistrationService.isRegistered()).thenReturn(true);
        when(mockRuntimeRegistrationService.getEdgeRuntimeId()).thenReturn("EDGE-TEST-001");
        when(mockAiConnexClient.getPendingDeployments("EDGE-TEST-001")).thenReturn(List.of("DEPLOY-001", "DEPLOY-002"));

        // Act
        pollingService.pollPendingDeployments();

        // Assert
        verify(mockDeploymentService, times(1)).resolveAndInstall("DEPLOY-001");
        verify(mockDeploymentService, times(1)).resolveAndInstall("DEPLOY-002");
    }

    @Test
    public void testPollingIndividualDeploymentExceptionDoesNotCrashScheduler() throws Exception {
        // Arrange
        when(mockRuntimeRegistrationService.isRegistered()).thenReturn(true);
        when(mockRuntimeRegistrationService.getEdgeRuntimeId()).thenReturn("EDGE-TEST-001");
        when(mockAiConnexClient.getPendingDeployments("EDGE-TEST-001")).thenReturn(List.of("DEPLOY-001", "DEPLOY-002"));

        doThrow(new IOException("Simulated network issue during DEPLOY-001"))
                .when(mockDeploymentService).resolveAndInstall("DEPLOY-001");

        // Act
        pollingService.pollPendingDeployments();

        // Assert
        verify(mockDeploymentService, times(1)).resolveAndInstall("DEPLOY-001");
        // DEPLOY-002 should still be processed despite DEPLOY-001 failing!
        verify(mockDeploymentService, times(1)).resolveAndInstall("DEPLOY-002");
    }
}
