package com.iconnex.edge.infrastructure;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

/**
 * Generic HTTP client with retries, timeouts, and partial download verification.
 * Decoupled from AWS SDK, compatible with any HTTP/HTTPS URL including AWS S3 pre-signed URLs.
 */
@Component
@Slf4j
public class HttpArtifactClient implements ArtifactClient {

    @Value("${wp500.runtime.download.max-attempts:3}")
    private int maxAttempts;

    @Value("${wp500.runtime.download.retry-delay-ms:1000}")
    private long retryDelayMs;

    @Value("${wp500.runtime.download.connect-timeout-seconds:15}")
    private int connectTimeoutSeconds;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build();

    @Override
    public void download(String downloadUrl, Path targetPath) throws IOException {
        log.info("[DOWNLOAD] Commencing artifact download from URL: {}", downloadUrl);

        if (targetPath.getParent() != null) {
            Files.createDirectories(targetPath.getParent());
        }

        int attempt = 0;
        IOException lastException = null;

        while (attempt < maxAttempts) {
            attempt++;
            try {
                executeDownload(downloadUrl, targetPath);
                log.info("[DOWNLOAD] Successfully downloaded file to target: {}", targetPath);
                return;
            } catch (IOException e) {
                lastException = e;
                log.warn("[DOWNLOAD] Attempt {} of {} failed: {}", attempt, maxAttempts, e.getMessage());
                if (attempt < maxAttempts) {
                    try {
                        Thread.sleep(retryDelayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Download interrupted during retry delay", ie);
                    }
                }
            }
        }

        // Clean up target file if it was partially written
        try {
            Files.deleteIfExists(targetPath);
        } catch (IOException ce) {
            log.error("[DOWNLOAD] Failed to delete corrupted file path: {}", targetPath, ce);
        }

        throw new IOException("Failed to download artifact after " + maxAttempts + " attempts", lastException);
    }

    private void executeDownload(String url, Path targetPath) throws IOException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(connectTimeoutSeconds))
                .GET()
                .build();

        try {
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

            int status = response.statusCode();
            if (status >= 400) {
                throw new IOException("HTTP status " + status + " received from server.");
            }

            long expectedLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);

            try (InputStream is = response.body()) {
                Files.copy(is, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }

            // Verify file size for partial download detection
            long actualLength = Files.size(targetPath);
            if (expectedLength != -1L && actualLength != expectedLength) {
                throw new IOException("Download size mismatch. Expected: " + expectedLength + ", Got: " + actualLength);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted", e);
        }
    }
}
