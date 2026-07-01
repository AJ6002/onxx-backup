package com.iconnex.edge.application;

import lombok.Getter;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class MetricsTracker {

    private final AtomicLong inferenceHits = new AtomicLong(0);
    private final AtomicLong inferenceSuccess = new AtomicLong(0);
    private final AtomicLong inferenceFailed = new AtomicLong(0);
    private final AtomicLong totalInferenceLatencyMs = new AtomicLong(0);

    private final AtomicLong installHits = new AtomicLong(0);
    private final AtomicLong installSuccess = new AtomicLong(0);
    private final AtomicLong installFailed = new AtomicLong(0);

    private final AtomicLong healthHits = new AtomicLong(0);

    private final Queue<String> recentEvents = new ConcurrentLinkedQueue<>();
    private static final int MAX_EVENTS = 20;

    public void incrementInference(boolean success, long latencyMs) {
        inferenceHits.incrementAndGet();
        if (success) {
            inferenceSuccess.incrementAndGet();
            totalInferenceLatencyMs.addAndGet(latencyMs);
        } else {
            inferenceFailed.incrementAndGet();
        }
    }

    public void incrementInstall(boolean success) {
        installHits.incrementAndGet();
        if (success) {
            installSuccess.incrementAndGet();
        } else {
            installFailed.incrementAndGet();
        }
    }

    public void incrementHealth() {
        healthHits.incrementAndGet();
    }

    public void addEvent(String event) {
        recentEvents.offer(event);
        while (recentEvents.size() > MAX_EVENTS) {
            recentEvents.poll();
        }
    }

    public long getInferenceHits() {
        return inferenceHits.get();
    }

    public long getInferenceSuccess() {
        return inferenceSuccess.get();
    }

    public long getInferenceFailed() {
        return inferenceFailed.get();
    }

    public double getAvgInferenceLatencyMs() {
        long successCount = inferenceSuccess.get();
        if (successCount == 0) {
            return 0.0;
        }
        return (double) totalInferenceLatencyMs.get() / successCount;
    }

    public long getInstallHits() {
        return installHits.get();
    }

    public long getInstallSuccess() {
        return installSuccess.get();
    }

    public long getInstallFailed() {
        return installFailed.get();
    }

    public long getHealthHits() {
        return healthHits.get();
    }

    public List<String> getRecentEvents() {
        return new ArrayList<>(recentEvents);
    }

    /**
     * Returns an atomic snapshot of all current counters for use in health reports.
     */
    public MetricsSnapshot getSnapshot() {
        long total   = inferenceHits.get();
        long success = inferenceSuccess.get();
        long avgLat  = success > 0 ? totalInferenceLatencyMs.get() / success : 0;
        return new MetricsSnapshot(total, success, avgLat);
    }

    /**
     * Immutable snapshot of metrics counters captured at a point in time.
     */
    @Getter
    public static class MetricsSnapshot {
        private final long totalInferences;
        private final long successfulInferences;
        private final double averageLatencyMs;

        MetricsSnapshot(long total, long successful, double avgLatencyMs) {
            this.totalInferences        = total;
            this.successfulInferences   = successful;
            this.averageLatencyMs       = avgLatencyMs;
        }
    }
}
