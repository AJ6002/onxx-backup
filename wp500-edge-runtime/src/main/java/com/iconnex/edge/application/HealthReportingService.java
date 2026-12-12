package com.iconnex.edge.application;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.application.port.dto.HealthReportRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.time.Instant;
import java.util.UUID;

/**
 * Sends periodic health heartbeats to AI ConneX.
 *
 * <p>Runs on a configurable fixed-rate schedule (default: 60 seconds).
 * Collects real JVM, OS, and inference metrics and posts them via {@link AiConnexClient}.
 *
 * <h3>Recommendations implemented:</h3>
 * <ul>
 *   <li>#7  — Retry and backoff: consecutive failures are counted; after {@code maxConsecutiveFailures}
 *             the service backs off to a warning log and skips the beat until recovery (simple backoff).</li>
 *   <li>#13 — Frozen health schema: all fields in {@link HealthReportRequest} are defined statically.</li>
 *   <li>#15 — Correlation: each report carries a unique {@code requestId} + {@code edgeRuntimeId}.</li>
 * </ul>
 */
@Service
@EnableScheduling
@RequiredArgsConstructor
@Slf4j
public class HealthReportingService {

    private final AiConnexClient             aiConnexClient;
    private final RuntimeRegistrationService registrationService;
    private final ActiveModelManager         activeModelManager;
    private final MetricsTracker             metricsTracker;

    /** Number of consecutive heartbeat failures before backing off. */
    @Value("${wp500.ai-connex.health.max-consecutive-failures:5}")
    private int maxConsecutiveFailures;

    private int consecutiveFailures = 0;
    private long nextAllowedRunTime = 0L;

    // ── Scheduler ─────────────────────────────────────────────────────────────

    /**
     * Fires on a fixed rate. Rate is configurable via
     * {@code wp500.ai-connex.health.interval-ms} (default 60 000 ms = 1 minute).
     */
    @Scheduled(fixedRateString = "${wp500.ai-connex.health.interval-ms:60000}")
    public void sendHeartbeat() {
        if (!registrationService.isRegistered()) {
            log.debug("[HEALTH] Skipping heartbeat — runtime is not yet registered with AI ConneX.");
            return;
        }

        long now = System.currentTimeMillis();
        if (now < nextAllowedRunTime) {
            log.debug("[HEALTH] Skipping heartbeat — backing off until {}", nextAllowedRunTime);
            return;
        }

        try {
            HealthReportRequest report = buildReport();
            aiConnexClient.sendHealthReport(report);
            consecutiveFailures = 0;
            nextAllowedRunTime = 0L;
            log.debug("[HEALTH] Heartbeat sent successfully. edgeRuntimeId={}", report.getEdgeRuntimeId());
        } catch (AiConnexClientException e) {
            consecutiveFailures++;
            long backoffMs = Math.min(1000L * (long) Math.pow(2, consecutiveFailures), 300_000L); // Max 5 minutes
            nextAllowedRunTime = System.currentTimeMillis() + backoffMs;
            log.warn("[HEALTH] Heartbeat failed (HTTP {}, consecutive={}), backing off for {}ms: {}",
                    e.getHttpStatus(), consecutiveFailures, backoffMs, e.getMessage());
        } catch (Exception e) {
            consecutiveFailures++;
            long backoffMs = Math.min(1000L * (long) Math.pow(2, consecutiveFailures), 300_000L); // Max 5 minutes
            nextAllowedRunTime = System.currentTimeMillis() + backoffMs;
            log.warn("[HEALTH] Unexpected heartbeat error (consecutive={}), backing off for {}ms: {}",
                    consecutiveFailures, backoffMs, e.getMessage());
        }
    }

    // ── Report Builder ────────────────────────────────────────────────────────

    private HealthReportRequest buildReport() {
        MemoryMXBean          memBean = ManagementFactory.getMemoryMXBean();
        OperatingSystemMXBean osBean  = ManagementFactory.getOperatingSystemMXBean();

        long heapUsedMb = memBean.getHeapMemoryUsage().getUsed()  / (1024 * 1024);
        long heapMaxMb  = memBean.getHeapMemoryUsage().getMax()   / (1024 * 1024);
        long gcCount    = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(gc -> gc.getCollectionCount() > 0 ? gc.getCollectionCount() : 0)
                .sum();

        double loadAvg  = osBean.getSystemLoadAverage();
        double cpuUsage;
        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            cpuUsage = sunOs.getCpuLoad() * 100.0;
        } else {
            cpuUsage = -1.0;
        }

        var metrics         = metricsTracker.getSnapshot();
        long   totalInfer   = metrics.getTotalInferences();
        long   successInfer = metrics.getSuccessfulInferences();
        double successRate  = totalInfer > 0 ? (double) successInfer / totalInfer : 1.0;
        double avgLatency   = metrics.getAverageLatencyMs();

        var activePkg = activeModelManager.getActivePackage();

        return HealthReportRequest.builder()
                .schemaVersion("v1")
                .requestId(UUID.randomUUID().toString())
                .edgeRuntimeId(registrationService.getEdgeRuntimeId())
                .timestamp(Instant.now().toString())
                .runtimeState(activeModelManager.getRuntimeState().name())
                .activePackageId(activePkg != null ? activePkg.getVersion().getPackageId() : null)
                .jvm(HealthReportRequest.JvmMetrics.builder()
                        .heapUsedMb(heapUsedMb)
                        .heapMaxMb(heapMaxMb)
                        .gcCount(gcCount)
                        .build())
                .os(HealthReportRequest.OsMetrics.builder()
                        .loadAvg(loadAvg)
                        .cpuUsagePercent(cpuUsage)
                        .build())
                .inference(HealthReportRequest.InferenceMetrics.builder()
                        .totalInferences(totalInfer)
                        .successRate(successRate)
                        .avgLatencyMs(avgLatency)
                        .build())
                .build();
    }
}
