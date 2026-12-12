# Phase 4 — S3 Artifact Download Integration Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove AWS SDK dependencies from the execution plane (`wp500-edge-runtime`) and move them exclusively to the **Mock Control Plane** (`mock-control-plane`) to generate AWS S3 pre-signed URLs for private buckets, while implementing a robust generic HTTP client with retries in the runtime.

**Architecture:**
The execution plane requests package downloads strictly over HTTP/HTTPS URLs. It is decoupled from cloud provider SDKs (AWS, Azure, etc.). The control plane (`mock-control-plane`) uses the S3 SDK to generate pre-signed URLs for the private bucket `iconnex-edge-packages-akshay` and returns them in the resolved manifest. The runtime uses a native `HttpClient` with retry backoff to download the ZIP directly from AWS S3 over HTTPS.

```text
  +-----------------------------------------------------------+
  |              Mock Control Plane (Port 8082)               |
  |  - Uses AWS SDK S3 Presigner                              |
  |  - Generates temporary S3 Pre-signed URL                  |
  +---------------------------┬-------------------------------+
                              │
                              │ Resolve Ref
                              ▼
  +-----------------------------------------------------------+
  |               WP500 Edge Runtime (Port 8081)              |
  |  - Decoupled from AWS SDK                                 |
  |  - Uses native HTTP Client with retries                   |
  +---------------------------┬-------------------------------+
                              │
                              │ HTTP GET (with signature)
                              ▼
  +-----------------------------------------------------------+
  |                      AWS S3 Bucket                        |
  +-----------------------------------------------------------+
```

**Tech Stack:** Java 17, Spring Boot 3.3.0, AWS Java SDK v2 (S3/Presigner in mock control plane only).

## Global Constraints
- Target Java version: 17
- Spring Boot version: 3.3.0
- No external AWS/S3 dependencies or SDK imports in the `wp500-edge-runtime` final build.
- Mock Control Plane generates pre-signed URLs with a 15-minute duration.

---

## File Structure

### Files to Delete in `wp500-edge-runtime`
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/S3Configuration.java` (AWS S3 SDK Client Config)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/configuration/AwsProperties.java` (AWS S3 Specific properties)

### Files to Create in `wp500-edge-runtime`
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/HttpArtifactClient.java` (Generic HTTP Client with Retries & Partial Download Guards)

### Files to Modify
- `x:/TAS/onxx/wp500-edge-runtime/pom.xml` (Remove AWS SDK dependency)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/application/PackageInstallationService.java` (Change Autowired dependency to `HttpArtifactClient`)
- `x:/TAS/onxx/wp500-edge-runtime/src/main/resources/application.yaml` (Prune old S3 settings and define retry configs)
- `x:/TAS/onxx/mock-control-plane/pom.xml` (Add AWS SDK dependency for generating pre-signed URLs)
- `x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/controller/MockDeploymentController.java` (Integrate S3 Presigner and generate pre-signed package URLs)
- `x:/TAS/onxx/mock-control-plane/src/main/resources/application.properties` (Configure S3 bucket name and region)

---

### Task 1: Clean Up S3 SDK Dependencies from Edge Runtime

Prune the AWS SDK dependency from the execution plane's Maven pom and remove the AWS configuration classes.

**Files:**
- Modify: `x:/TAS/onxx/wp500-edge-runtime/pom.xml`
- Modify: `x:/TAS/onxx/wp500-edge-runtime/src/main/resources/application.yaml`
- Delete: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/S3Configuration.java`
- Delete: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/configuration/AwsProperties.java`

- [ ] **Step 1: Edit `pom.xml`**
  Remove the S3 AWS dependency block:
  ```xml
          <!-- AWS SDK for S3 -->
          <dependency>
              <groupId>software.amazon.awssdk</groupId>
              <artifactId>s3</artifactId>
              <version>${aws.sdk.version}</version>
          </dependency>
  ```
  Prune properties element `<aws.sdk.version>`.

- [ ] **Step 2: Edit `application.yaml`**
  Remove `wp500.aws` configuration structure.
  Add download retry configuration parameters under `wp500.runtime`:
  ```yaml
  wp500:
    runtime:
      workspace-root: /data/runtime
      download:
        max-attempts: 3
        retry-delay-ms: 1000
        connect-timeout-seconds: 15
  ```

- [ ] **Step 3: Delete files**
  Delete `S3Configuration.java` and `AwsProperties.java`.

- [ ] **Step 4: Verify Compilation Fails**
  Run: `mvn clean test-compile` inside `wp500-edge-runtime`.
  Expected: FAIL on `S3ArtifactClient` missing `S3Client` bean or imports.

---

### Task 2: Implement S3 Pre-signing in Mock Control Plane

Add AWS S3 SDK to the Control Plane and implement pre-signed URL generation.

**Files:**
- Modify: `x:/TAS/onxx/mock-control-plane/pom.xml`
- Modify: `x:/TAS/onxx/mock-control-plane/src/main/resources/application.properties`
- Modify: `x:/TAS/onxx/mock-control-plane/src/main/java/com/iconnex/mock/controller/MockDeploymentController.java`

- [ ] **Step 1: Add AWS SDK to `mock-control-plane/pom.xml`**
  Add dependency for AWS S3 and Presigner:
  ```xml
          <!-- AWS SDK for S3 (Control Plane only) -->
          <dependency>
              <groupId>software.amazon.awssdk</groupId>
              <artifactId>s3</artifactId>
              <version>2.25.15</version>
          </dependency>
  ```

- [ ] **Step 2: Edit `application.properties`**
  Configure bucket properties:
  ```properties
  aws.s3.bucket=iconnex-edge-packages-akshay
  aws.s3.region=ap-south-1
  ```

- [ ] **Step 3: Edit `MockDeploymentController.java`**
  Initialize `S3Presigner` bean and implement `generatePresignedUrl(String key)`.
  Integrate it in `createDeployment` so that `packageUrl` and `artifact.url` point to the real AWS S3 pre-signed URL.
  Implement a safe fallback to `localhost` if local AWS credentials cannot be found on the host machine.

---

### Task 3: Implement the Generic HTTP Artifact Client on Edge Runtime

Create a robust, retryable download service using Java's built-in `HttpClient` that validates content length and cleans up partial downloads upon failure.

**Files:**
- Create: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/HttpArtifactClient.java`
- Delete: `x:/TAS/onxx/wp500-edge-runtime/src/main/java/com/iconnex/edge/infrastructure/S3ArtifactClient.java`

- [ ] **Step 1: Write `HttpArtifactClient.java`**
  Implement the `ArtifactClient` interface.
  Inject retry properties and write the download loop:
  ```java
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
  ```

- [ ] **Step 2: Delete `S3ArtifactClient.java`**
  Delete the old file.

- [ ] **Step 3: Update `PackageInstallationService.java` imports**
  Ensure the autowired bean uses the clean implementation.

---

### Task 4: Verify and Test the E2E S3 Flow

Run unit and integration tests to verify the setup compiles and tests pass.

- [ ] **Step 1: Run all tests**
  Run `mvn clean test` in both `mock-control-plane` and `wp500-edge-runtime`.
  Expected: BUILD SUCCESS (all tests passing).
