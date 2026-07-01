package com.iconnex.mock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Bootstrap entry point for the Mock AI ConneX Control Plane.
 *
 * <p>Runs on port {@code 8082} (configured in {@code application.properties}).
 * <p>
 * This mock simulates the following AI ConneX APIs:
 * <ul>
 *   <li>{@code POST  /api/v1/runtime/register}                   — runtime registration</li>
 *   <li>{@code GET   /api/v1/deployments/by-reference/{id}}      — manifest resolution</li>
 *   <li>{@code POST  /api/v1/deployments/status}                 — deployment lifecycle updates</li>
 *   <li>{@code POST  /api/v1/runtime/health}                     — health heartbeats</li>
 *   <li>{@code POST  /api/v1/audit/events}                       — audit event ingestion</li>
 * </ul>
 *
 * <p>Switching to production AI ConneX requires only a URL change in the WP500 runtime configuration
 * ({@code wp500.ai-connex.base-url}).
 */
@SpringBootApplication
public class MockControlPlaneApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockControlPlaneApplication.class, args);
    }
}
