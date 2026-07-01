package com.iconnex.edge.application;

import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.domain.EdgePackage;
import com.iconnex.edge.domain.PredictionResult;
import com.iconnex.edge.infrastructure.InferenceEngine;
import com.iconnex.edge.infrastructure.parser.IoMapParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class InferenceService {

    private final ActiveModelManager activeModelManager;
    private final InferenceEngine inferenceEngine;
    private final IoMapParser ioMapParser;
    private final TagMappingEngine tagMappingEngine;

    private final ExecutorService inferenceExecutor = Executors.newFixedThreadPool(
            Runtime.getRuntime().availableProcessors(),
            r -> {
                Thread t = new Thread(r, "inference-worker");
                t.setDaemon(true);
                return t;
            }
    );

    public PredictionResult performInference(String requestedModelId, Map<String, ?> requestInputs) throws IOException {
        if (activeModelManager.getRuntimeState() != com.iconnex.edge.domain.RuntimeState.ACTIVE) {
            throw new IllegalStateException("Runtime is not ready. Current state: " + activeModelManager.getRuntimeState());
        }

        EdgePackage activePackage = activeModelManager.getActivePackage();
        if (activePackage == null) {
            throw new IllegalStateException("No active model package deployed");
        }

        String activeId = activePackage.getVersion().getPackageId();
        if (!activeId.equals(requestedModelId)) {
            throw new IllegalArgumentException("Requested modelId '" + requestedModelId + "' does not match active model '" + activeId + "'");
        }

        // Get IoMap from cache, or fall back to parsing from disk
        IoMap ioMap = activeModelManager.getActiveIoMap();
        if (ioMap == null) {
            Path ioMapPath = activePackage.getExtractionPath().resolve("io-map.json");
            if (Files.exists(ioMapPath)) {
                try {
                    ioMap = ioMapParser.parse(ioMapPath);
                } catch (Exception e) {
                    log.error("Failed to parse io-map.json on demand", e);
                    throw new IOException("Failed to parse active IO mappings from file", e);
                }
            } else {
                throw new IllegalStateException("No active model IO map configuration available");
            }
        }

        // Wrap mapping configuration inside ModelDescriptor domain model
        com.iconnex.edge.domain.ModelDescriptor descriptor = 
                com.iconnex.edge.domain.ModelDescriptor.from(activePackage.getVersion().getPackageId(), ioMap);

        // Perform dynamic type casting and mapping using TagMappingEngine
        Map<String, Float> modelInputs = tagMappingEngine.mapInputs(descriptor, requestInputs);
        java.util.List<String> orderedFeatures = tagMappingEngine.getOrderedFeatures(descriptor);

        // Execute inference using engine with timeout protection to prevent thread stalling
        PredictionResult engineResult;
        try {
            engineResult = CompletableFuture.supplyAsync(() -> {
                try {
                    return inferenceEngine.execute(modelInputs, orderedFeatures);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }, inferenceExecutor).get(500, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.error("ONNX inference execution timed out after 500ms");
            throw new com.iconnex.edge.api.exception.InferenceTimeoutException("Inference execution timed out", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException && cause.getCause() instanceof IOException) {
                throw (IOException) cause.getCause();
            }
            throw new IOException("Failed to execute inference", e);
        } catch (Exception e) {
            throw new IOException("Failed to execute inference", e);
        }

        // Map raw model outputs back to target tags from IoMap
        Map<String, Float> mappedOutputs = new HashMap<>();
        Map<String, Float> rawPredictions = engineResult.getPredictions();

        for (IoMap.OutputMapping mapping : ioMap.getOutputs()) {
            String outputName = mapping.getName();
            String targetTag = mapping.getTarget();

            if (rawPredictions.containsKey(outputName)) {
                mappedOutputs.put(targetTag, rawPredictions.get(outputName));
            } else if (ioMap.getOutputs().size() == 1) {
                // Single-output fallback: find the single base output tensor in rawPredictions (key without '[')
                String baseKey = rawPredictions.keySet().stream()
                        .filter(k -> !k.contains("["))
                        .findFirst()
                        .orElse(null);
                if (baseKey != null) {
                    mappedOutputs.put(targetTag, rawPredictions.get(baseKey));
                } else {
                    log.error("Failed to map output feature name: {} to target tag: {}", outputName, targetTag);
                    throw new IllegalStateException("Failed to map output feature: " + outputName);
                }
            } else {
                log.error("Failed to map output feature name: {} to target tag: {}", outputName, targetTag);
                throw new IllegalStateException("Failed to map output feature: " + outputName);
            }
        }

        log.info("Inference executed successfully. Inputs: {} -> Outputs: {} [{}ms]", requestInputs, mappedOutputs, engineResult.getInferenceLatencyMs());

        return PredictionResult.builder()
                .predictions(mappedOutputs)
                .inferenceLatencyMs(engineResult.getInferenceLatencyMs())
                .build();
    }
}
