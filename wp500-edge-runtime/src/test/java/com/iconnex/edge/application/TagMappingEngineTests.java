package com.iconnex.edge.application;

import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.domain.ModelDescriptor;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

public class TagMappingEngineTests {

    @Test
    public void testDataMappingAndTypeCasting() {
        IoMap ioMap = IoMap.builder()
                .inputs(List.of(
                        new IoMap.InputMapping("ambient_temperature_c", "TEMP"),
                        new IoMap.InputMapping("motor_speed_rpm", "RPM"),
                        new IoMap.InputMapping("motor_enabled", "ENABLED")
                ))
                .outputs(List.of(
                        new IoMap.OutputMapping("anomaly_score", "PLC.ANOMALY")
                ))
                .build();

        ModelDescriptor descriptor = ModelDescriptor.from("motor-model", ioMap);
        TagMappingEngine engine = new TagMappingEngine();

        // Feed float, int, and string inputs to map:
        Map<String, Object> rawTags = Map.of(
                "TEMP", 45.2f,
                "RPM", 1450,
                "ENABLED", "true"
        );

        Map<String, Float> mappedInputs = engine.mapInputs(descriptor, rawTags);

        assertEquals(45.2f, mappedInputs.get("ambient_temperature_c"), 0.001f);
        assertEquals(1450.0f, mappedInputs.get("motor_speed_rpm"), 0.001f);
        assertEquals(1.0f, mappedInputs.get("motor_enabled"), 0.001f);

        List<String> ordered = engine.getOrderedFeatures(descriptor);
        assertEquals(List.of("ambient_temperature_c", "motor_speed_rpm", "motor_enabled"), ordered);
    }

    @Test
    public void testMissingTagThrowsException() {
        IoMap ioMap = IoMap.builder()
                .inputs(List.of(
                        new IoMap.InputMapping("ambient_temperature_c", "TEMP"),
                        new IoMap.InputMapping("motor_speed_rpm", "RPM")
                ))
                .build();
        ModelDescriptor descriptor = ModelDescriptor.from("motor-model", ioMap);
        TagMappingEngine engine = new TagMappingEngine();

        Map<String, Object> rawTags = Map.of("OTHER", 1200f);

        com.iconnex.edge.api.exception.MissingTagsException ex = assertThrows(
                com.iconnex.edge.api.exception.MissingTagsException.class, 
                () -> engine.mapInputs(descriptor, rawTags)
        );
        assertTrue(ex.getMissingTags().contains("TEMP"));
        assertTrue(ex.getMissingTags().contains("RPM"));
        assertEquals(2, ex.getMissingTags().size());
    }
}
