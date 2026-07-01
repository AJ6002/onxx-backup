package com.iconnex.edge.infrastructure.parser;

import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.configuration.Manifest;
import com.iconnex.edge.configuration.RuntimeConfig;
import com.iconnex.edge.configuration.UiSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class ParserTests {

    @Autowired
    private ManifestParser manifestParser;

    @Autowired
    private IoMapParser ioMapParser;

    @Autowired
    private RuntimeConfigParser runtimeConfigParser;

    @Autowired
    private UiSchemaParser uiSchemaParser;

    @Test
    public void testParseValidManifest(@TempDir Path tempDir) throws IOException {
        String json = """
                {
                  "schemaVersion": "1.0",
                  "packageId": "motor-power-v1",
                  "version": "1.0.0",
                  "modelFile": "motor_power_model.onnx",
                  "modelType": "regression",
                  "createdBy": "Akshay",
                  "createdDate": "2026-06-19",
                  "onnxOpset": 17
                }
                """;
        Path file = tempDir.resolve("manifest.json");
        Files.writeString(file, json);

        Manifest manifest = manifestParser.parse(file);
        assertNotNull(manifest);
        assertEquals("1.0", manifest.getSchemaVersion());
        assertEquals("motor-power-v1", manifest.getPackageId());
        assertEquals("1.0.0", manifest.getVersion());
        assertEquals("motor_power_model.onnx", manifest.getModelFile());
        assertEquals("regression", manifest.getModelType());
        assertEquals("Akshay", manifest.getCreatedBy());
        assertEquals("2026-06-19", manifest.getCreatedDate());
        assertEquals(17, manifest.getOnnxOpset());
    }

    @Test
    public void testParseManifestWithPerFileChecksums(@TempDir Path tempDir) throws IOException {
        String json = """
                {
                  "schemaVersion": "1.0",
                  "packageId": "motor-power-v1",
                  "version": "1.0.0",
                  "modelFile": "motor_power_model.onnx",
                  "modelType": "regression",
                  "files": [
                    {
                      "name": "motor_power_model.onnx",
                      "sha256": "d4e5f6a7b8c9"
                    },
                    {
                      "name": "io-map.json",
                      "sha256": "a7b8c9d4e5f6"
                    }
                  ]
                }
                """;
        Path file = tempDir.resolve("manifest.json");
        Files.writeString(file, json);

        Manifest manifest = manifestParser.parse(file);
        assertNotNull(manifest);
        assertEquals("motor-power-v1", manifest.getPackageId());
        assertNotNull(manifest.getFiles());
        assertEquals(2, manifest.getFiles().size());
        assertEquals("motor_power_model.onnx", manifest.getFiles().get(0).getName());
        assertEquals("d4e5f6a7b8c9", manifest.getFiles().get(0).getSha256());
        assertEquals("io-map.json", manifest.getFiles().get(1).getName());
        assertEquals("a7b8c9d4e5f6", manifest.getFiles().get(1).getSha256());
    }

    @Test
    public void testParseValidIoMap(@TempDir Path tempDir) throws IOException {
        String json = """
                {
                  "inputs": [
                    {
                      "feature": "ambient_temperature_c",
                      "source": "PLC.MOTOR01.AMBIENT_TEMP"
                    }
                  ],
                  "outputs": [
                    {
                      "name": "power_consumption_kw",
                      "target": "PLC.MOTOR01.PREDICTED_POWER"
                    }
                  ]
                }
                """;
        Path file = tempDir.resolve("io-map.json");
        Files.writeString(file, json);

        IoMap ioMap = ioMapParser.parse(file);
        assertNotNull(ioMap);
        assertEquals(1, ioMap.getInputs().size());
        assertEquals("ambient_temperature_c", ioMap.getInputs().get(0).getFeature());
        assertEquals("PLC.MOTOR01.AMBIENT_TEMP", ioMap.getInputs().get(0).getSource());
        assertEquals(1, ioMap.getOutputs().size());
        assertEquals("power_consumption_kw", ioMap.getOutputs().get(0).getName());
    }

    @Test
    public void testParseValidRuntimeConfig(@TempDir Path tempDir) throws IOException {
        String yaml = """
                inference:
                  intervalSeconds: 30
                model:
                  file: motor_power_model.onnx
                logging:
                  level: INFO
                """;
        Path file = tempDir.resolve("runtime-config.yaml");
        Files.writeString(file, yaml);

        RuntimeConfig config = runtimeConfigParser.parse(file);
        assertNotNull(config);
        assertEquals(30, config.getInference().getIntervalSeconds());
        assertEquals("motor_power_model.onnx", config.getModel().getFile());
        assertEquals("INFO", config.getLogging().getLevel());
    }

    @Test
    public void testParseValidUiSchema(@TempDir Path tempDir) throws IOException {
        String json = """
                {
                  "title": "Motor Power Prediction",
                  "widgets": [
                    {
                      "name": "Predicted Power",
                      "unit": "kW",
                      "field": "power_consumption_kw"
                    }
                  ]
                }
                """;
        Path file = tempDir.resolve("ui-schema.json");
        Files.writeString(file, json);

        UiSchema uiSchema = uiSchemaParser.parse(file);
        assertNotNull(uiSchema);
        assertEquals("Motor Power Prediction", uiSchema.getTitle());
        assertEquals(1, uiSchema.getWidgets().size());
        assertEquals("Predicted Power", uiSchema.getWidgets().get(0).getName());
    }

    @Test
    public void testParseMalformedManifest(@TempDir Path tempDir) {
        String invalidJson = "{ invalid json }";
        Path file = tempDir.resolve("invalid-manifest.json");
        assertThrows(IOException.class, () -> {
            Files.writeString(file, invalidJson);
            manifestParser.parse(file);
        });
    }

    @Test
    public void testParseMissingFile() {
        Path missingFile = Path.of("does-not-exist.json");
        assertThrows(IllegalArgumentException.class, () -> {
            manifestParser.parse(missingFile);
        });
    }
}
