package com.iconnex.edge.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.application.port.dto.AuditEventBatchRequest;
import com.iconnex.edge.configuration.RuntimeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link AuditReportingService} covering:
 * <ul>
 *   <li>In-memory event buffering</li>
 *   <li>Upload to AI ConneX (happy path)</li>
 *   <li>Disk persistence on outage (Recommendation #8) and reload on startup</li>
 *   <li>Events remain buffered when upload fails</li>
 * </ul>
 *
 * <p>Spec reference: {@code specs/aiconnex-integration/spec.md} — "Audit Event Ingestion".
 */
public class AuditReportingServiceTests {

    @TempDir
    Path tempWorkspace;

    private AiConnexClient             mockClient;
    private RuntimeRegistrationService mockRegistrationService;
    private RuntimeProperties          runtimeProperties;
    private AuditReportingService      auditService;

    @BeforeEach
    public void setup() {
        mockClient              = Mockito.mock(AiConnexClient.class);
        mockRegistrationService = Mockito.mock(RuntimeRegistrationService.class);
        runtimeProperties       = Mockito.mock(RuntimeProperties.class);

        when(mockRegistrationService.isRegistered()).thenReturn(true);
        when(mockRegistrationService.getEdgeRuntimeId()).thenReturn("EDGE-TEST-01");
        when(runtimeProperties.getWorkspaceRoot()).thenReturn(tempWorkspace.toString());

        auditService = new AuditReportingService(
                mockClient, mockRegistrationService, runtimeProperties, new ObjectMapper());
    }

    // ── In-memory buffering ────────────────────────────────────────────────────

    /**
     * WHEN record() is called, events must be buffered in memory immediately.
     */
    @Test
    public void testEventsAreBufferedInMemory() {
        auditService.record("MODEL_DEPLOYED", "DEPLOY-001", "motor-power-v1", "Test deployment");
        auditService.record("MODEL_ROLLBACK",  null,          "motor-power-v0", "Test rollback");

        // Trigger upload to capture what was buffered
        doNothing().when(mockClient).sendAuditEvents(any());
        auditService.uploadBufferedEvents();

        ArgumentCaptor<AuditEventBatchRequest> captor = ArgumentCaptor.forClass(AuditEventBatchRequest.class);
        verify(mockClient, times(1)).sendAuditEvents(captor.capture());

        AuditEventBatchRequest batch = captor.getValue();
        assertEquals(2, batch.getEvents().size(), "Both events should be buffered and uploaded");
        assertEquals("MODEL_DEPLOYED", batch.getEvents().get(0).getEventType());
        assertEquals("MODEL_ROLLBACK",  batch.getEvents().get(1).getEventType());
        assertEquals("EDGE-TEST-01",   batch.getEdgeRuntimeId());
        assertEquals("v1",             batch.getSchemaVersion());
    }

    // ── Successful upload drains buffer ────────────────────────────────────────

    /**
     * WHEN the upload succeeds, the buffer must be fully drained.
     */
    @Test
    public void testSuccessfulUploadDrainsBuffer() {
        doNothing().when(mockClient).sendAuditEvents(any());

        auditService.record("INSTALL_FAILED", "DEPLOY-001", "pkg", "reason");
        auditService.uploadBufferedEvents();

        // Second upload should send nothing (buffer is empty)
        auditService.uploadBufferedEvents();
        verify(mockClient, times(1)).sendAuditEvents(any()); // only one call total
    }

    // ── Upload failure — events stay buffered ──────────────────────────────────

    /**
     * WHEN the AI ConneX API is unreachable during upload
     * THEN events SHALL remain buffered and be retried on the next cycle.
     */
    @Test
    public void testUploadFailureKeepsEventsBuffered() {
        doThrow(new AiConnexClientException("Connection refused", new RuntimeException()))
                .when(mockClient).sendAuditEvents(any());

        auditService.record("MODEL_DEPLOYED", "DEPLOY-001", "motor-power-v1", "details");
        auditService.uploadBufferedEvents(); // fails

        // Verify the event is still in the buffer by making the second call succeed
        doNothing().when(mockClient).sendAuditEvents(any());
        auditService.uploadBufferedEvents(); // succeeds on retry

        // Should have been called twice (first fail, then success)
        verify(mockClient, times(2)).sendAuditEvents(any());
    }

    /**
     * WHEN the AI ConneX API returns a 500 Server Error
     * THEN events SHALL remain buffered for retry.
     */
    @Test
    public void testServerErrorKeepsEventsBuffered() {
        doThrow(new AiConnexClientException("Server Error", 500))
                .when(mockClient).sendAuditEvents(any());

        auditService.record("STARTUP", null, null, "Boot event");
        auditService.uploadBufferedEvents();

        // Now fix the client and retry
        doNothing().when(mockClient).sendAuditEvents(any());
        auditService.uploadBufferedEvents();

        verify(mockClient, times(2)).sendAuditEvents(any());
    }

    // ── Disk persistence and reload ────────────────────────────────────────────

    /**
     * WHEN persistBufferToDisk() is called
     * THEN the buffered events SHALL be written to cache/audit/audit-buffer.json.
     */
    @Test
    public void testBufferIsPersisteddToDisk() throws IOException {
        auditService.record("MODEL_DEPLOYED", "DEPLOY-001", "motor-power-v1", "Persist test");

        auditService.persistBufferToDisk();

        Path bufferFile = tempWorkspace.resolve("cache/audit/audit-buffer.json");
        assertTrue(bufferFile.toFile().exists(), "audit-buffer.json must exist after persistBufferToDisk()");

        String content = Files.readString(bufferFile, StandardCharsets.UTF_8);
        assertTrue(content.contains("MODEL_DEPLOYED"), "Persisted file must contain buffered events");
        assertTrue(content.contains("DEPLOY-001"));
    }

    /**
     * WHEN the application restarts and loadBufferFromDisk() is called
     * THEN previously persisted events SHALL be reloaded into memory for retry.
     */
    @Test
    public void testBufferIsReloadedFromDiskOnStartup() throws IOException {
        // Pre-create the buffer file as if a previous JVM session wrote it
        Path bufferDir  = tempWorkspace.resolve("cache/audit");
        Files.createDirectories(bufferDir);
        Path bufferFile = bufferDir.resolve("audit-buffer.json");

        String persistedJson = """
                [
                  {
                    "eventType":       "INSTALL_FAILED",
                    "deploymentRefId": "DEPLOY-002",
                    "packageId":       "motor-power-v2",
                    "requestId":       "req-persisted-001",
                    "timestamp":       "2026-06-25T10:00:00Z",
                    "details":         "Persisted from previous session"
                  }
                ]
                """;
        Files.writeString(bufferFile, persistedJson, StandardCharsets.UTF_8);

        // Act — simulate startup reload
        auditService.loadBufferFromDisk();

        // Assert — file is deleted after loading (events are now in memory)
        assertFalse(bufferFile.toFile().exists(), "audit-buffer.json must be deleted after loading");

        // Assert — events are now in memory and uploadable
        doNothing().when(mockClient).sendAuditEvents(any());
        auditService.uploadBufferedEvents();

        ArgumentCaptor<AuditEventBatchRequest> captor = ArgumentCaptor.forClass(AuditEventBatchRequest.class);
        verify(mockClient, times(1)).sendAuditEvents(captor.capture());

        AuditEventBatchRequest batch = captor.getValue();
        assertEquals(1, batch.getEvents().size(), "Reloaded events must be uploaded");
        assertEquals("INSTALL_FAILED", batch.getEvents().get(0).getEventType());
        assertEquals("DEPLOY-002",     batch.getEvents().get(0).getDeploymentRefId());
    }

    /**
     * WHEN persistBufferToDisk() is called with an empty buffer
     * THEN no file should be written.
     */
    @Test
    public void testEmptyBufferDoesNotWriteToDisk() {
        auditService.persistBufferToDisk();

        Path bufferFile = tempWorkspace.resolve("cache/audit/audit-buffer.json");
        assertFalse(bufferFile.toFile().exists(), "No file should be written when buffer is empty");
    }

    // ── Not-registered guard ──────────────────────────────────────────────────

    /**
     * WHEN the runtime is not yet registered with AI ConneX
     * THEN uploadBufferedEvents() SHALL skip the upload and not call the client.
     */
    @Test
    public void testUploadSkippedWhenNotRegistered() {
        when(mockRegistrationService.isRegistered()).thenReturn(false);

        auditService.record("MODEL_DEPLOYED", "DEPLOY-001", "motor-power-v1", "Skip test");
        auditService.uploadBufferedEvents();

        verify(mockClient, never()).sendAuditEvents(any());
    }

    // ── Correlation fields ─────────────────────────────────────────────────────

    /**
     * WHEN events are uploaded, the batch SHALL carry the edgeRuntimeId and a requestId.
     */
    @Test
    public void testBatchIncludesCorrelationFields() {
        doNothing().when(mockClient).sendAuditEvents(any());
        when(mockRegistrationService.getEdgeRuntimeId()).thenReturn("EDGE-CORR-55");

        auditService.record("STARTUP", null, null, "Boot event");
        auditService.uploadBufferedEvents();

        ArgumentCaptor<AuditEventBatchRequest> captor = ArgumentCaptor.forClass(AuditEventBatchRequest.class);
        verify(mockClient).sendAuditEvents(captor.capture());

        AuditEventBatchRequest batch = captor.getValue();
        assertEquals("EDGE-CORR-55", batch.getEdgeRuntimeId(), "Batch must carry edgeRuntimeId");
        assertNotNull(batch.getRequestId(), "Batch must have a requestId");
        assertFalse(batch.getRequestId().isBlank(), "requestId must not be blank");
        assertEquals("v1", batch.getSchemaVersion(), "Batch must carry schemaVersion v1");
    }
}
