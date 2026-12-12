package com.iconnex.mock.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;

@Service
@Slf4j
public class InferenceStorageService {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${aws.s3.bucket:iconnex-edge-packages-akshay}")
    private String s3Bucket;

    @Value("${aws.s3.region:ap-south-1}")
    private String s3Region;

    @Value("${mock.packages.dir:x:/TAS/onxx/packages}")
    private String packagesDir;

    private S3Client s3Client;

    @PostConstruct
    public void init() {
        try {
            this.s3Client = S3Client.builder()
                    .region(Region.of(s3Region))
                    .build();
            log.info("[MOCK-STORAGE] Initialized AWS S3 client for region: {}", s3Region);
        } catch (Exception e) {
            log.warn("[MOCK-STORAGE] Could not initialize AWS S3 client (offline fallback will be used): {}", e.getMessage());
            this.s3Client = null;
        }
    }

    public void storeResult(Map<String, Object> payload) {
        String deviceId = (String) payload.getOrDefault("deviceId", "unknown-device");
        String timestampStr = (String) payload.getOrDefault("timestamp", Instant.now().toString());

        // Parse date for partition path
        String yearPartition;
        String monthPartition;
        try {
            Instant instant = Instant.parse(timestampStr);
            yearPartition = DateTimeFormatter.ofPattern("yyyy")
                    .withZone(ZoneOffset.UTC)
                    .format(instant);
            monthPartition = DateTimeFormatter.ofPattern("MM")
                    .withZone(ZoneOffset.UTC)
                    .format(instant);
        } catch (Exception e) {
            Instant now = Instant.now();
            yearPartition = DateTimeFormatter.ofPattern("yyyy")
                    .withZone(ZoneOffset.UTC)
                    .format(now);
            monthPartition = DateTimeFormatter.ofPattern("MM")
                    .withZone(ZoneOffset.UTC)
                    .format(now);
        }

        String uuid = UUID.randomUUID().toString();
        // File-safe timestamp for naming
        String safeTimestamp = timestampStr.replace(":", "-").replace("Z", "").replace("T", "_");
        String s3Key = String.format("inference-data/%s/%s/%s/%s-%s.json", deviceId, yearPartition, monthPartition, safeTimestamp, uuid);

        String jsonContent;
        try {
            jsonContent = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload);
        } catch (Exception e) {
            log.error("[MOCK-STORAGE] Failed to serialize inference result payload: {}", e.getMessage());
            return;
        }

        boolean s3Success = false;
        if (s3Client != null) {
            try {
                log.info("[MOCK-STORAGE] Attempting S3 upload: bucket={}, key={}", s3Bucket, s3Key);
                PutObjectRequest putRequest = PutObjectRequest.builder()
                        .bucket(s3Bucket)
                        .key(s3Key)
                        .contentType("application/json")
                        .build();

                s3Client.putObject(putRequest, RequestBody.fromString(jsonContent));
                log.info("[MOCK-STORAGE] Uploaded inference result to S3: s3://{}/{}", s3Bucket, s3Key);
                s3Success = true;
            } catch (Exception e) {
                log.warn("[MOCK-STORAGE] S3 upload failed. Reason: {}. Falling back to local storage.", e.getMessage());
            }
        }

        if (!s3Success) {
            storeLocal(deviceId, yearPartition, monthPartition, safeTimestamp + "-" + uuid + ".json", jsonContent);
        }
    }

    private void storeLocal(String deviceId, String yearPartition, String monthPartition, String filename, String jsonContent) {
        try {
            // Write to a local workspace folder "mock-s3" relative to mock.packages.dir
            Path localBaseDir = Paths.get(packagesDir).getParent().resolve("mock-s3").resolve("inference-data")
                    .resolve(deviceId).resolve(yearPartition).resolve(monthPartition);
            
            Files.createDirectories(localBaseDir);
            Path targetFile = localBaseDir.resolve(filename);
            
            Files.writeString(targetFile, jsonContent);
            log.info("[MOCK-STORAGE][FALLBACK] Stored inference result locally at: {}", targetFile.toAbsolutePath());
        } catch (Exception e) {
            log.error("[MOCK-STORAGE] Critical: Failed to save fallback local inference result: {}", e.getMessage(), e);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (s3Client != null) {
            try {
                s3Client.close();
                log.info("[MOCK-STORAGE] Closed AWS S3 client.");
            } catch (Exception e) {
                log.warn("[MOCK-STORAGE] Error closing S3 client: {}", e.getMessage());
            }
        }
    }
}
