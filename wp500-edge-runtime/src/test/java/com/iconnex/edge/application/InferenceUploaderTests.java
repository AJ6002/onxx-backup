package com.iconnex.edge.application;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.dto.InferenceResultRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class InferenceUploaderTests {

    private AiConnexClient mockClient;
    private RuntimeRegistrationService mockRegistrationService;
    private InferenceUploader inferenceUploader;

    @BeforeEach
    public void setup() {
        mockClient = Mockito.mock(AiConnexClient.class);
        mockRegistrationService = Mockito.mock(RuntimeRegistrationService.class);
        when(mockRegistrationService.getEdgeRuntimeId()).thenReturn("EDGE-TEST-12345");
        inferenceUploader = new InferenceUploader(mockClient, mockRegistrationService);
    }

    @Test
    public void testSuccessfulAsyncUpload() throws Exception {
        // Arrange
        CountDownLatch latch = new CountDownLatch(1);
        doAnswer(invocation -> {
            latch.countDown();
            return null;
        }).when(mockClient).sendInferenceResult(any(InferenceResultRequest.class));

        Map<String, Object> rawInputs = Map.of(
                "Test_Reg_1", 25.0,
                "Test_Reg_2", "60.0"
        );
        Map<String, Float> mappedOutputs = Map.of("AI_Motor_Power_Output", 16.25f);

        // Act
        inferenceUploader.uploadResultAsync("motor-power-v1", "1.0.0", rawInputs, mappedOutputs, 45);

        // Wait for async task execution
        boolean completed = latch.await(2, TimeUnit.SECONDS);
        assertTrue(completed, "Upload task was not executed by background thread pool");

        // Assert
        ArgumentCaptor<InferenceResultRequest> captor = ArgumentCaptor.forClass(InferenceResultRequest.class);
        verify(mockClient, times(1)).sendInferenceResult(captor.capture());

        InferenceResultRequest request = captor.getValue();
        assertEquals("EDGE-TEST-12345", request.getDeviceId());
        assertEquals("motor-power-v1", request.getModelId());
        assertEquals("1.0.0", request.getVersion());
        assertEquals(45, request.getLatencyMs());
        
        // Assert float casting
        assertEquals(25.0f, request.getInputs().get("Test_Reg_1"));
        assertEquals(60.0f, request.getInputs().get("Test_Reg_2"));
        
        assertEquals(16.25f, request.getPrediction().get("AI_Motor_Power_Output"));
        assertNotNull(request.getTimestamp(), "Timestamp must be generated");
        assertTrue(request.getTimestamp().endsWith("Z"), "Timestamp must be UTC formatted");
    }

    @Test
    public void testUploadExceptionIsCaughtAndLogged() throws Exception {
        // Arrange
        CountDownLatch latch = new CountDownLatch(1);
        doAnswer(invocation -> {
            latch.countDown();
            throw new RuntimeException("Simulated connection timeout/failure");
        }).when(mockClient).sendInferenceResult(any());

        // Act & Assert
        // This call must return immediately and must NOT throw an exception since it is async and best-effort.
        assertDoesNotThrow(() -> {
            inferenceUploader.uploadResultAsync(
                    "motor-power-v1",
                    "1.0.0",
                    Map.of("Test_Reg_1", 25),
                    Map.of("AI_Motor_Power_Output", 16.25f),
                    45
            );
        });

        // Wait for task to run and throw exception in background
        boolean completed = latch.await(2, TimeUnit.SECONDS);
        assertTrue(completed, "Upload task did not complete in background thread");
        
        // Verify client was indeed called
        verify(mockClient, times(1)).sendInferenceResult(any());
    }
}
