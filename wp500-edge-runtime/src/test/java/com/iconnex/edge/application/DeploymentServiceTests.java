package com.iconnex.edge.application;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.dto.DeploymentManifestResponse;
import com.iconnex.edge.application.port.dto.DeploymentManifestResponse.ArtifactMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

public class DeploymentServiceTests {

    private AiConnexClient             mockAiConnexClient;
    private PackageInstallationService  mockPackageInstallationService;
    private RuntimeRegistrationService  mockRuntimeRegistrationService;
    private DeploymentService          deploymentService;

    @BeforeEach
    public void setup() {
        mockAiConnexClient             = mock(AiConnexClient.class);
        mockPackageInstallationService  = mock(PackageInstallationService.class);
        mockRuntimeRegistrationService  = mock(RuntimeRegistrationService.class);

        when(mockRuntimeRegistrationService.getEdgeRuntimeId()).thenReturn("EDGE-TEST-001");

        deploymentService = new DeploymentService(
                mockAiConnexClient,
                mockPackageInstallationService,
                mockRuntimeRegistrationService
        );
    }

    @Test
    public void testResolveAndInstallSuccess() throws Exception {
        // Arrange
        DeploymentManifestResponse manifest = new DeploymentManifestResponse();
        manifest.setDeploymentRefId("DEPLOY-001");
        manifest.setPackageId("motor-power-v1");
        manifest.setPackageVersion("1.0.0");
        manifest.setExpiresAt(Instant.now().plusSeconds(3600).toString()); // 1 hour in future

        ArtifactMetadata artifact = new ArtifactMetadata();
        artifact.setUrl("http://some-s3-bucket/motor-power-v1.zip");
        artifact.setChecksum("checksum-v1");
        manifest.setArtifact(artifact);

        when(mockAiConnexClient.resolveDeploymentManifest(anyString(), anyString(), anyString()))
                .thenReturn(manifest);

        // Act
        deploymentService.resolveAndInstall("DEPLOY-001");

        // Assert
        verify(mockPackageInstallationService, times(1))
                .installPackage("http://some-s3-bucket/motor-power-v1.zip", "checksum-v1");
    }

    @Test
    public void testResolveAndInstallExpiredThrowsException() throws Exception {
        // Arrange
        DeploymentManifestResponse manifest = new DeploymentManifestResponse();
        manifest.setDeploymentRefId("DEPLOY-001");
        manifest.setPackageId("motor-power-v1");
        manifest.setPackageVersion("1.0.0");
        manifest.setExpiresAt(Instant.now().minusSeconds(10).toString()); // 10 seconds in past (expired)

        ArtifactMetadata artifact = new ArtifactMetadata();
        artifact.setUrl("http://some-s3-bucket/motor-power-v1.zip");
        artifact.setChecksum("checksum-v1");
        manifest.setArtifact(artifact);

        when(mockAiConnexClient.resolveDeploymentManifest(anyString(), anyString(), anyString()))
                .thenReturn(manifest);

        // Act & Assert
        IOException exception = assertThrows(IOException.class, () -> {
            deploymentService.resolveAndInstall("DEPLOY-001");
        });

        assertTrue(exception.getMessage().contains("expired"), "Exception message should mention expiration");
        verify(mockPackageInstallationService, never()).installPackage(anyString(), anyString());
    }
}
