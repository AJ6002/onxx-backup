package com.iconnex.edge.infrastructure;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.application.port.dto.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * HTTP implementation of {@link AiConnexClient} using Spring {@link RestClient}.
 *
 * <p>All calls are synchronous. Retry/backoff is handled by the calling service
 * (e.g. {@link com.iconnex.edge.application.HealthReportingService} uses
 * {@code @Retryable}). This class is solely responsible for HTTP transport.
 *
 * <h3>Recommendations implemented:</h3>
 * <ul>
 *   <li>#1  — Base URL is externally configurable; switching to production requires no code change.</li>
 *   <li>#4  — All paths use {@code /api/v1/} prefix.</li>
 *   <li>#7  — Timeout configured via {@code wp500.ai-connex.timeout-seconds}.</li>
 *   <li>#15 — Correlation headers ({@code X-Edge-Runtime-Id}, {@code X-Request-Id}) injected on all calls.</li>
 * </ul>
 */
@Component
@Slf4j
public class HttpAiConnexClient implements AiConnexClient {

    private final RestClient restClient;

    public HttpAiConnexClient(com.iconnex.edge.configuration.RuntimeProperties runtimeProperties) {
        String baseUrl = runtimeProperties.getControlPlane().getBaseUrl();
        int connectTimeout = runtimeProperties.getControlPlane().getConnectTimeoutMs();
        int readTimeout = runtimeProperties.getControlPlane().getReadTimeoutMs();

        org.springframework.http.client.SimpleClientHttpRequestFactory requestFactory = 
                new org.springframework.http.client.SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader("Accept",       MediaType.APPLICATION_JSON_VALUE)
                .build();

        log.info("[CONNEX-CLIENT] Initialized HttpAiConnexClient. Base URL: {}, ConnectTimeout: {}ms, ReadTimeout: {}ms",
                baseUrl, connectTimeout, readTimeout);
    }

    // ── POST /api/v1/runtime/register ─────────────────────────────────────────

    @Override
    @org.springframework.retry.annotation.Retryable(
            retryFor = {AiConnexClientException.class},
            exceptionExpression = "httpStatus == -1 or httpStatus >= 500",
            maxAttempts = 3,
            backoff = @org.springframework.retry.annotation.Backoff(delay = 1000, multiplier = 2.0, maxDelay = 10000)
    )
    public RegistrationResponse register(RegistrationRequest request) {
        log.info("[CONNEX-CLIENT] Registering runtime. deviceSerial={}", request.getDeviceSerial());
        try {
            RegistrationResponse response = restClient.post()
                    .uri("/api/v1/runtime/register")
                    .body(request)
                    .retrieve()
                    .body(RegistrationResponse.class);

            log.info("[CONNEX-CLIENT] Registration accepted. edgeRuntimeId={}", response != null ? response.getEdgeRuntimeId() : "null");
            return response;
        } catch (Exception e) {
            throw wrapException("/api/v1/runtime/register", e);
        }
    }

    // ── GET /api/v1/deployments/by-reference/{id} ────────────────────────────

    @Override
    @org.springframework.retry.annotation.Retryable(
            retryFor = {AiConnexClientException.class},
            exceptionExpression = "httpStatus == -1 or httpStatus >= 500",
            maxAttempts = 3,
            backoff = @org.springframework.retry.annotation.Backoff(delay = 1000, multiplier = 2.0, maxDelay = 10000)
    )
    public DeploymentManifestResponse resolveDeploymentManifest(String deploymentRefId,
                                                                  String edgeRuntimeId,
                                                                  String requestId) {
        log.info("[CONNEX-CLIENT] Resolving deployment manifest. ref={}, edgeRuntimeId={}, requestId={}",
                deploymentRefId, edgeRuntimeId, requestId);
        try {
            DeploymentManifestResponse response = restClient.get()
                    .uri("/api/v1/deployments/by-reference/{refId}", deploymentRefId)
                    .header("X-Edge-Runtime-Id", edgeRuntimeId != null ? edgeRuntimeId : "unknown")
                    .header("X-Request-Id",      requestId      != null ? requestId      : "unknown")
                    .retrieve()
                    .body(DeploymentManifestResponse.class);

            log.info("[CONNEX-CLIENT] Manifest resolved. packageId={} version={}",
                    response != null ? response.getPackageId()      : "null",
                    response != null ? response.getPackageVersion()  : "null");
            return response;
        } catch (Exception e) {
            throw wrapException("/api/v1/deployments/by-reference/" + deploymentRefId, e);
        }
    }

    // ── POST /api/v1/deployments/status ─────────────────────────────────────

    @Override
    @org.springframework.retry.annotation.Retryable(
            retryFor = {AiConnexClientException.class},
            exceptionExpression = "httpStatus == -1 or httpStatus >= 500",
            maxAttempts = 3,
            backoff = @org.springframework.retry.annotation.Backoff(delay = 1000, multiplier = 2.0, maxDelay = 10000)
    )
    public void reportDeploymentStatus(DeploymentStatusRequest request) {
        log.info("[CONNEX-CLIENT] Reporting deployment status. ref={} status={} edgeRuntimeId={}",
                request.getDeploymentRefId(), request.getStatus(), request.getEdgeRuntimeId());
        try {
            restClient.post()
                    .uri("/api/v1/deployments/status")
                    .header("X-Edge-Runtime-Id", request.getEdgeRuntimeId() != null ? request.getEdgeRuntimeId() : "unknown")
                    .header("X-Request-Id",      request.getRequestId()      != null ? request.getRequestId()      : "unknown")
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            throw wrapException("/api/v1/deployments/status", e);
        }
    }

    // ── POST /api/v1/runtime/health ──────────────────────────────────────────

    @Override
    @org.springframework.retry.annotation.Retryable(
            retryFor = {AiConnexClientException.class},
            exceptionExpression = "httpStatus == -1 or httpStatus >= 500",
            maxAttempts = 3,
            backoff = @org.springframework.retry.annotation.Backoff(delay = 1000, multiplier = 2.0, maxDelay = 10000)
    )
    public void sendHealthReport(HealthReportRequest report) {
        log.debug("[CONNEX-CLIENT] Sending health heartbeat. edgeRuntimeId={} state={}",
                report.getEdgeRuntimeId(), report.getRuntimeState());
        try {
            restClient.post()
                    .uri("/api/v1/runtime/health")
                    .header("X-Edge-Runtime-Id", report.getEdgeRuntimeId() != null ? report.getEdgeRuntimeId() : "unknown")
                    .header("X-Request-Id",      report.getRequestId()      != null ? report.getRequestId()      : "unknown")
                    .body(report)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            throw wrapException("/api/v1/runtime/health", e);
        }
    }

    // ── POST /api/v1/audit/events ────────────────────────────────────────────

    @Override
    @org.springframework.retry.annotation.Retryable(
            retryFor = {AiConnexClientException.class},
            exceptionExpression = "httpStatus == -1 or httpStatus >= 500",
            maxAttempts = 3,
            backoff = @org.springframework.retry.annotation.Backoff(delay = 1000, multiplier = 2.0, maxDelay = 10000)
    )
    public void sendAuditEvents(AuditEventBatchRequest batch) {
        int count = batch.getEvents() != null ? batch.getEvents().size() : 0;
        log.info("[CONNEX-CLIENT] Uploading audit events batch. count={} edgeRuntimeId={}",
                count, batch.getEdgeRuntimeId());
        try {
            restClient.post()
                    .uri("/api/v1/audit/events")
                    .header("X-Edge-Runtime-Id", batch.getEdgeRuntimeId() != null ? batch.getEdgeRuntimeId() : "unknown")
                    .header("X-Request-Id",      batch.getRequestId()      != null ? batch.getRequestId()      : "unknown")
                    .body(batch)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            throw wrapException("/api/v1/audit/events", e);
        }
    }

    @Override
    @org.springframework.retry.annotation.Retryable(
            retryFor = {AiConnexClientException.class},
            exceptionExpression = "httpStatus == -1 or httpStatus >= 500",
            maxAttempts = 3,
            backoff = @org.springframework.retry.annotation.Backoff(delay = 1000, multiplier = 2.0, maxDelay = 10000)
    )
    public java.util.List<String> getPendingDeployments(String edgeRuntimeId) {
        log.debug("[CONNEX-CLIENT] Querying pending deployments for edgeRuntimeId={}", edgeRuntimeId);
        try {
            @SuppressWarnings("unchecked")
            java.util.List<java.util.Map<String, Object>> response = restClient.get()
                    .uri("/api/v1/deployments/pending")
                    .header("X-Edge-Runtime-Id", edgeRuntimeId != null ? edgeRuntimeId : "unknown")
                    .header("X-Request-Id",      java.util.UUID.randomUUID().toString())
                    .retrieve()
                    .body(java.util.List.class);

            java.util.List<String> pendingRefs = new java.util.ArrayList<>();
            if (response != null) {
                for (java.util.Map<String, Object> item : response) {
                    String refId = (String) item.get("deploymentRefId");
                    if (refId != null) {
                        pendingRefs.add(refId);
                    }
                }
            }
            return pendingRefs;
        } catch (Exception e) {
            throw wrapException("/api/v1/deployments/pending", e);
        }
    }

    // ── POST /api/v1/inference-results ───────────────────────────────────────

    @Override
    @org.springframework.retry.annotation.Retryable(
            retryFor = {AiConnexClientException.class},
            exceptionExpression = "httpStatus == -1 or httpStatus >= 500",
            maxAttempts = 2,
            backoff = @org.springframework.retry.annotation.Backoff(delay = 1000)
    )
    public void sendInferenceResult(InferenceResultRequest request) {
        log.debug("[CONNEX-CLIENT] Sending inference result. modelId={} deviceId={}",
                request.getModelId(), request.getDeviceId());
        try {
            restClient.post()
                    .uri("/api/v1/inference-results")
                    .header("X-Edge-Runtime-Id", request.getDeviceId() != null ? request.getDeviceId() : "unknown")
                    .header("X-Request-Id",      java.util.UUID.randomUUID().toString())
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            throw wrapException("/api/v1/inference-results", e);
        }
    }

    // ── Exception wrapping ────────────────────────────────────────────────────

    private AiConnexClientException wrapException(String path, Exception e) {
        if (e instanceof HttpClientErrorException httpEx) {
            log.warn("[CONNEX-CLIENT] HTTP client error on {}: {} {}", path,
                    httpEx.getStatusCode().value(), httpEx.getStatusText());
            return new AiConnexClientException(
                    "AI ConneX returned " + httpEx.getStatusCode().value() + " for " + path,
                    httpEx.getStatusCode().value());
        }
        if (e instanceof HttpServerErrorException httpEx) {
            log.error("[CONNEX-CLIENT] HTTP server error on {}: {} {}", path,
                    httpEx.getStatusCode().value(), httpEx.getStatusText());
            return new AiConnexClientException(
                    "AI ConneX returned " + httpEx.getStatusCode().value() + " for " + path,
                    httpEx.getStatusCode().value());
        }
        if (e instanceof ResourceAccessException) {
            log.error("[CONNEX-CLIENT] Network/connection error on {}: {}", path, e.getMessage());
            return new AiConnexClientException("Network failure calling " + path, e);
        }
        log.error("[CONNEX-CLIENT] Unexpected error on {}: {}", path, e.getMessage(), e);
        return new AiConnexClientException("Unexpected failure calling " + path, e);
    }
}
