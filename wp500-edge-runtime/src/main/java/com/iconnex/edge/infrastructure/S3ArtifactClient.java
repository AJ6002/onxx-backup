package com.iconnex.edge.infrastructure;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

@Component
@RequiredArgsConstructor
@Slf4j
public class S3ArtifactClient implements ArtifactClient {

    private final S3Client s3Client;
    private final HttpClient httpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();

    @Override
    public void download(String downloadUrl, Path targetPath) throws IOException {
        log.info("Downloading artifact from: {} to target: {}", downloadUrl, targetPath);

        // Ensure parent directories exist
        if (targetPath.getParent() != null) {
            Files.createDirectories(targetPath.getParent());
        }

        if (downloadUrl.startsWith("s3://")) {
            downloadFromS3Uri(downloadUrl, targetPath);
        } else {
            downloadFromHttpUrl(downloadUrl, targetPath);
        }
    }

    private void downloadFromS3Uri(String s3Uri, Path targetPath) throws IOException {
        try {
            URI uri = URI.create(s3Uri);
            String bucket = uri.getHost();
            String key = uri.getPath();
            if (key.startsWith("/")) {
                key = key.substring(1);
            }
            log.info("Downloading via S3 client: bucket={}, key={}", bucket, key);

            GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .build();

            try (InputStream is = s3Client.getObject(getObjectRequest)) {
                Files.copy(is, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.error("Failed to download from S3 URI: {}", s3Uri, e);
            throw new IOException("Failed S3 URI download", e);
        }
    }

    private void downloadFromHttpUrl(String httpUrl, Path targetPath) throws IOException {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(httpUrl))
                    .GET()
                    .build();

            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

            if (response.statusCode() >= 400) {
                throw new IOException("HTTP download failed with status code: " + response.statusCode());
            }

            try (InputStream is = response.body()) {
                Files.copy(is, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
            log.info("Successfully downloaded from URL to {}", targetPath);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted", e);
        } catch (Exception e) {
            log.error("Failed to download from HTTP URL: {}", httpUrl, e);
            throw new IOException("Failed HTTP download", e);
        }
    }
}
