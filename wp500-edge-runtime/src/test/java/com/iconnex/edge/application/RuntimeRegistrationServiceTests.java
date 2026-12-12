package com.iconnex.edge.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.application.port.dto.RegistrationResponse;
import com.iconnex.edge.configuration.RuntimeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link RuntimeRegistrationService} registration cache persistence.
 *
 * <p>Tests are isolated using a temporary directory for workspace — no WP500 filesystem required.
 *
 * <p>Covers spec scenarios from {@code specs/aiconnex-integration/spec.md}:
 * <ul>
 *   <li>Device registration on first boot (no device-id.json present)</li>
 *   <li>Cached registration retrieval on subsequent boots (device-id.json present)</li>
 *   <li>Registration failure does not block the runtime (Recommendation #6)</li>
 *   <li>Corrupt device-id.json triggers re-registration</li>
 * </ul>
 */
public class RuntimeRegistrationServiceTests {

    @TempDir
    Path tempWorkspace;

    private AiConnexClient mockClient;
    private RuntimeProperties runtimeProperties;
    private ActiveModelManager mockActiveModelManager;
    private RuntimeRegistrationService registrationService;

    @BeforeEach
    public void setup() throws Exception {
        mockClient             = Mockito.mock(AiConnexClient.class);
        runtimeProperties      = mockRuntimeProperties(tempWorkspace.toString());
        mockActiveModelManager = Mockito.mock(ActiveModelManager.class);
        
        when(mockActiveModelManager.getRuntimeState()).thenReturn(com.iconnex.edge.domain.RuntimeState.UNREGISTERED);

        registrationService = new RuntimeRegistrationService(
                mockClient, runtimeProperties, new ObjectMapper(), mockActiveModelManager);
    }

    // ── Scenario: First boot (no device-id.json) ──────────────────────────────

    /**
     * WHEN the application starts and no device-id.json is present
     * THEN the system SHALL invoke the registration API and persist the edgeRuntimeId to disk.
     */
    @Test
    public void testFirstBootRegistersAndPersists() throws IOException {
        // Arrange
        RegistrationResponse response = new RegistrationResponse();
        response.setEdgeRuntimeId("EDGE-TESTID-01");
        response.setAccepted(true);
        response.setRequestId("req-001");
        when(mockClient.register(any())).thenReturn(response);

        // Act
        registrationService.ensureRegistered();

        // Assert — registration was called exactly once
        verify(mockClient, times(1)).register(any());

        // Assert — identity was persisted to device-id.json
        Path deviceIdFile = tempWorkspace.resolve("device-id.json");
        assertTrue(deviceIdFile.toFile().exists(), "device-id.json must be created on first boot");

        String content = Files.readString(deviceIdFile, StandardCharsets.UTF_8);
        assertTrue(content.contains("EDGE-TESTID-01"), "device-id.json must contain the assigned edgeRuntimeId");

        // Assert — in-memory ID is populated
        assertEquals("EDGE-TESTID-01", registrationService.getEdgeRuntimeId());
        assertTrue(registrationService.isRegistered());
    }

    // ── Scenario: Subsequent boot (device-id.json exists) ────────────────────

    /**
     * WHEN the application starts and a valid device-id.json is already present
     * THEN the system SHALL read the edgeRuntimeId from disk and bypass registration.
     */
    @Test
    public void testSubsequentBootLoadsFromCache() throws IOException {
        // Pre-create device-id.json with a known identity
        Path deviceIdFile = tempWorkspace.resolve("device-id.json");
        String existingJson = """
                {
                  "edgeRuntimeId": "EDGE-CACHED-99",
                  "registeredAt": "2026-01-01T00:00:00Z",
                  "schemaVersion": "v1"
                }
                """;
        Files.writeString(deviceIdFile, existingJson, StandardCharsets.UTF_8);

        // Act
        registrationService.ensureRegistered();

        // Assert — registration API was NOT called (cached path)
        verify(mockClient, never()).register(any());

        // Assert — in-memory ID matches what was on disk
        assertEquals("EDGE-CACHED-99", registrationService.getEdgeRuntimeId());
        assertTrue(registrationService.isRegistered());
    }

    // ── Scenario: Registration failure must not block runtime ─────────────────

    /**
     * WHEN the AI ConneX registration API fails with a network error
     * THEN the runtime SHALL continue without a registered identity (Recommendation #6).
     */
    @Test
    public void testRegistrationFailureDoesNotBlockRuntime() {
        // Arrange — client throws a connection-level failure
        when(mockClient.register(any()))
                .thenThrow(new AiConnexClientException("Connection refused", new RuntimeException("refused")));

        // Act — must not throw
        assertDoesNotThrow(() -> registrationService.ensureRegistered());

        // Assert — runtime operates unregistered
        assertFalse(registrationService.isRegistered());
        assertEquals("UNREGISTERED", registrationService.getEdgeRuntimeId());

        // Assert — no device-id.json was created
        Path deviceIdFile = tempWorkspace.resolve("device-id.json");
        assertFalse(deviceIdFile.toFile().exists(), "device-id.json must NOT be created when registration fails");
    }

    /**
     * WHEN the AI ConneX registration API returns a 500 Server Error
     * THEN the runtime SHALL continue without a registered identity (Recommendation #6).
     */
    @Test
    public void testRegistrationServerErrorDoesNotBlockRuntime() {
        when(mockClient.register(any()))
                .thenThrow(new AiConnexClientException("Server Error", 500));

        assertDoesNotThrow(() -> registrationService.ensureRegistered());
        assertFalse(registrationService.isRegistered());
        assertEquals("UNREGISTERED", registrationService.getEdgeRuntimeId());
    }

    // ── Scenario: Corrupt device-id.json triggers re-registration ─────────────

    /**
     * WHEN device-id.json exists but is corrupt (invalid JSON)
     * THEN the system SHALL re-register and overwrite the file.
     */
    @Test
    public void testCorruptDeviceIdTriggersReRegistration() throws IOException {
        // Arrange — write corrupt JSON
        Path deviceIdFile = tempWorkspace.resolve("device-id.json");
        Files.writeString(deviceIdFile, "{ this is not valid json !!!", StandardCharsets.UTF_8);

        RegistrationResponse response = new RegistrationResponse();
        response.setEdgeRuntimeId("EDGE-RECOVERED-42");
        response.setAccepted(true);
        response.setRequestId("req-recover");
        when(mockClient.register(any())).thenReturn(response);

        // Act
        registrationService.ensureRegistered();

        // Assert — re-registration happened
        verify(mockClient, times(1)).register(any());
        assertEquals("EDGE-RECOVERED-42", registrationService.getEdgeRuntimeId());

        // Assert — file was overwritten with valid content
        String content = Files.readString(deviceIdFile, StandardCharsets.UTF_8);
        assertTrue(content.contains("EDGE-RECOVERED-42"));
    }

    /**
     * WHEN device-id.json exists but contains a blank edgeRuntimeId
     * THEN the system SHALL re-register to obtain a valid identity.
     */
    @Test
    public void testBlankEdgeRuntimeIdTriggersReRegistration() throws IOException {
        Path deviceIdFile = tempWorkspace.resolve("device-id.json");
        Files.writeString(deviceIdFile, """
                { "edgeRuntimeId": "", "registeredAt": "2026-01-01T00:00:00Z" }
                """, StandardCharsets.UTF_8);

        RegistrationResponse response = new RegistrationResponse();
        response.setEdgeRuntimeId("EDGE-FRESH-77");
        response.setAccepted(true);
        response.setRequestId("req-fresh");
        when(mockClient.register(any())).thenReturn(response);

        registrationService.ensureRegistered();

        verify(mockClient, times(1)).register(any());
        assertEquals("EDGE-FRESH-77", registrationService.getEdgeRuntimeId());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private RuntimeProperties mockRuntimeProperties(String workspaceRoot) {
        RuntimeProperties props = Mockito.mock(RuntimeProperties.class);
        when(props.getWorkspaceRoot()).thenReturn(workspaceRoot);
        return props;
    }
}
