package com.iconnex.edge.application;

import com.iconnex.edge.application.port.AiConnexClient;
import com.iconnex.edge.application.port.AiConnexClientException;
import com.iconnex.edge.domain.RuntimeState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;

/**
 * Periodically queries AI ConneX for pending deployments and runs them.
 *
 * <h3>Architectural role (Pull-based Deployment Client):</h3>
 * <ul>
 *   <li><b>Decoupling:</b> Shifts deployment initiation from Control Plane push to Edge Runtime pull.</li>
 *   <li><b>Resilience:</b> Loops through pending items sequentially, catching exceptions per-item so a failure doesn't block other tasks.</li>
 * </ul>
 */
@Service
@EnableScheduling
@RequiredArgsConstructor
@Slf4j
public class DeploymentPollingService {

    private final AiConnexClient             aiConnexClient;
    private final RuntimeRegistrationService registrationService;
    private final DeploymentService          deploymentService;
    private final ActiveModelManager         activeModelManager;

    /**
     * Polls for pending deployments on a fixed delay.
     * Configurable via {@code wp500.ai-connex.deployment-poll.interval-ms} (default 5000 ms).
     */
    @Scheduled(fixedDelayString = "${wp500.ai-connex.deployment-poll.interval-ms:5000}")
    public void pollPendingDeployments() {
        RuntimeState currentState = activeModelManager.getRuntimeState();
        if (currentState != RuntimeState.IDLE && 
            currentState != RuntimeState.ACTIVE && 
            currentState != RuntimeState.REGISTERED &&
            currentState != RuntimeState.UNREGISTERED) {
            log.debug("[POLL] Skipping deployment poll — runtime is busy with state: {}", currentState);
            return;
        }

        if (!registrationService.isRegistered()) {
            log.debug("[POLL] Skipping deployment poll — runtime is not yet registered with AI ConneX.");
            return;
        }

        String edgeRuntimeId = registrationService.getEdgeRuntimeId();
        log.debug("[POLL] Checking for pending deployments for: {}", edgeRuntimeId);

        try {
            List<String> pendingDeployments = aiConnexClient.getPendingDeployments(edgeRuntimeId);
            if (pendingDeployments != null && !pendingDeployments.isEmpty()) {
                log.info("[POLL] Found {} pending deployment(s). Processing...", pendingDeployments.size());
                for (String refId : pendingDeployments) {
                    try {
                        log.info("[POLL] Resolving and installing deployment reference: {}", refId);
                        deploymentService.resolveAndInstall(refId);
                        log.info("[POLL] Successfully processed deployment reference: {}", refId);
                    } catch (IOException e) {
                        log.error("[POLL] Failed to process deployment reference: {}. Error: {}", refId, e.getMessage(), e);
                    } catch (Exception e) {
                        log.error("[POLL] Unexpected error processing deployment reference: {}. Error: {}", refId, e.getMessage(), e);
                    }
                }
            }
        } catch (AiConnexClientException e) {
            log.warn("[POLL] Failed to query pending deployments (HTTP {}): {}", e.getHttpStatus(), e.getMessage());
        } catch (Exception e) {
            log.error("[POLL] Unexpected error during deployment poll: {}", e.getMessage(), e);
        }
    }
}
