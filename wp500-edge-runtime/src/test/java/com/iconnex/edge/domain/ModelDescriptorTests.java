package com.iconnex.edge.domain;

import com.iconnex.edge.configuration.IoMap;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

public class ModelDescriptorTests {

    @Test
    public void testModelDescriptorWrapsIoMap() {
        IoMap ioMap = IoMap.builder()
                .inputs(List.of(new IoMap.InputMapping("ambient_temperature_c", "TEMP")))
                .outputs(List.of(new IoMap.OutputMapping("anomaly_score", "PLC.ANOMALY")))
                .build();

        ModelDescriptor descriptor = ModelDescriptor.from("motor-model", ioMap);
        assertEquals("motor-model", descriptor.getModelId());
        assertEquals(1, descriptor.getInputs().size());
        assertEquals("ambient_temperature_c", descriptor.getInputs().get(0).getFeature());
        assertEquals("TEMP", descriptor.getInputs().get(0).getSource());
        assertEquals(1, descriptor.getOutputs().size());
        assertEquals("anomaly_score", descriptor.getOutputs().get(0).getName());
        assertEquals("PLC.ANOMALY", descriptor.getOutputs().get(0).getTarget());
    }

    @Test
    public void testNewStatesExist() {
        assertNotNull(RuntimeState.valueOf("DRAINING"));
        assertNotNull(RuntimeState.valueOf("WARMUP"));
    }
}

