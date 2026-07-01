package com.iconnex.edge.application;

import com.iconnex.edge.configuration.Manifest;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.ModelVersion;
import com.iconnex.edge.domain.RuntimeState;
import com.iconnex.edge.infrastructure.ChecksumValidator;
import com.iconnex.edge.infrastructure.InferenceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest
public class ModelIntegrityRollbackTests {

    @Autowired
    private ModelDeploymentService modelDeploymentService;

    @Autowired
    private ActiveModelManager activeModelManager;

    @MockBean
    private InferenceEngine inferenceEngine;

    @Autowired
    private ChecksumValidator checksumValidator;

    private Path lkgDir;
    private Path activeDir;

    @BeforeEach
    public void setup(@TempDir Path tempDir) throws IOException {
        activeModelManager.unloadModel(inferenceEngine);
        lkgDir = tempDir.resolve("lkg-pkg");
        activeDir = tempDir.resolve("active-pkg");
        Files.createDirectories(lkgDir);
        Files.createDirectories(activeDir);
    }

    @AfterEach
    public void tearDown() {
        activeModelManager.unloadModel(inferenceEngine);
    }

    @Test
    public void testRollbackWithValidPerFileChecksums() throws IOException {
        // 1. Create a model file in the LKG directory
        Path modelFile = lkgDir.resolve("model.onnx");
        Files.writeString(modelFile, "dummy-model-content");
        String calculatedSha = checksumValidator.calculateSha256(modelFile);

        // 2. Create the manifest with per-file checksums
        String manifestJson = String.format("""
                {
                  "packageId": "lkg-package",
                  "version": "1.0.0",
                  "modelFile": "model.onnx",
                  "files": [
                    {
                      "name": "model.onnx",
                      "sha256": "%s"
                    }
                  ]
                }
                """, calculatedSha);
        Files.writeString(lkgDir.resolve("manifest.json"), manifestJson);

        // Prepare the packages
        ModelVersion lkgVersion = ModelVersion.builder()
                .packageId("lkg-package")
                .packageVersion("1.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-lkg")
                .build();
        EdgePackage lkgPkg = EdgePackage.builder()
                .version(lkgVersion)
                .extractionPath(lkgDir)
                .active(false)
                .build();

        ModelVersion activeVersion = ModelVersion.builder()
                .packageId("active-package")
                .packageVersion("2.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-active")
                .build();
        EdgePackage activePkg = EdgePackage.builder()
                .version(activeVersion)
                .extractionPath(activeDir)
                .active(false)
                .build();

        // Load LKG then load Active, so LKG is in the fallback slot
        activeModelManager.loadModel(lkgPkg, modelFile, inferenceEngine);
        activeModelManager.loadModel(activePkg, activeDir.resolve("model.onnx"), inferenceEngine);

        // Verify that LKG is registered
        assertEquals(activePkg, activeModelManager.getActivePackage());
        assertEquals(lkgPkg, activeModelManager.getLkgPackage());

        // Clear mock invocations from setup and loading
        clearInvocations(inferenceEngine);

        // 3. Trigger rollback and verify success
        assertDoesNotThrow(() -> modelDeploymentService.rollbackCurrentDeployment("Test valid rollback"));
        verify(inferenceEngine, times(1)).loadModel(any()); // only rollback load
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertEquals(lkgPkg, activeModelManager.getActivePackage());
    }

    @Test
    public void testRollbackWithInvalidPerFileChecksums() throws IOException {
        // 1. Create a model file in LKG directory
        Path modelFile = lkgDir.resolve("model.onnx");
        Files.writeString(modelFile, "dummy-model-content");

        // 2. Create the manifest with an incorrect checksum
        String manifestJson = """
                {
                  "packageId": "lkg-package",
                  "version": "1.0.0",
                  "modelFile": "model.onnx",
                  "files": [
                    {
                      "name": "model.onnx",
                      "sha256": "wrong-sha256-value-here"
                    }
                  ]
                }
                """;
        Files.writeString(lkgDir.resolve("manifest.json"), manifestJson);

        ModelVersion lkgVersion = ModelVersion.builder()
                .packageId("lkg-package")
                .packageVersion("1.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-lkg")
                .build();
        EdgePackage lkgPkg = EdgePackage.builder()
                .version(lkgVersion)
                .extractionPath(lkgDir)
                .active(false)
                .build();

        ModelVersion activeVersion = ModelVersion.builder()
                .packageId("active-package")
                .packageVersion("2.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-active")
                .build();
        EdgePackage activePkg = EdgePackage.builder()
                .version(activeVersion)
                .extractionPath(activeDir)
                .active(false)
                .build();

        activeModelManager.loadModel(lkgPkg, modelFile, inferenceEngine);
        activeModelManager.loadModel(activePkg, activeDir.resolve("model.onnx"), inferenceEngine);

        // Clear mock invocations from setup and loading
        clearInvocations(inferenceEngine);

        // 3. Trigger rollback, expect validation failure and engine unload
        modelDeploymentService.rollbackCurrentDeployment("Test invalid rollback");
        
        // Assert state transitions to UNREGISTERED due to failed integrity check
        assertEquals(RuntimeState.UNREGISTERED, activeModelManager.getRuntimeState());
        assertNull(activeModelManager.getActivePackage());
        verify(inferenceEngine, times(1)).unloadModel(); // should unload after failed integrity rollback
    }

    @Test
    public void testRollbackWithNoPerFileChecksumsFallback() throws IOException {
        // 1. Create a model file in LKG directory
        Path modelFile = lkgDir.resolve("model.onnx");
        Files.writeString(modelFile, "dummy-model-content");

        // 2. Create the manifest WITHOUT files array
        String manifestJson = """
                {
                  "packageId": "lkg-package",
                  "version": "1.0.0",
                  "modelFile": "model.onnx"
                }
                """;
        Files.writeString(lkgDir.resolve("manifest.json"), manifestJson);

        ModelVersion lkgVersion = ModelVersion.builder()
                .packageId("lkg-package")
                .packageVersion("1.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-lkg")
                .build();
        EdgePackage lkgPkg = EdgePackage.builder()
                .version(lkgVersion)
                .extractionPath(lkgDir)
                .active(false)
                .build();

        ModelVersion activeVersion = ModelVersion.builder()
                .packageId("active-package")
                .packageVersion("2.0.0")
                .modelVersionId("model.onnx")
                .checksum("checksum-active")
                .build();
        EdgePackage activePkg = EdgePackage.builder()
                .version(activeVersion)
                .extractionPath(activeDir)
                .active(false)
                .build();

        activeModelManager.loadModel(lkgPkg, modelFile, inferenceEngine);
        activeModelManager.loadModel(activePkg, activeDir.resolve("model.onnx"), inferenceEngine);

        // Clear mock invocations from setup and loading
        clearInvocations(inferenceEngine);

        // 3. Trigger rollback, falls back to existence/size check and succeeds
        assertDoesNotThrow(() -> modelDeploymentService.rollbackCurrentDeployment("Test fallback rollback"));
        verify(inferenceEngine, times(1)).loadModel(any());
        assertEquals(RuntimeState.ACTIVE, activeModelManager.getRuntimeState());
        assertEquals(lkgPkg, activeModelManager.getActivePackage());
    }
}
