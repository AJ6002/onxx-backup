package com.iconnex.mock.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.File;

/**
 * Serves model package ZIP files for download.
 *
 * <p>Place ZIPs in the directory configured by {@code mock.packages.dir}
 * (default: {@code /data/runtime/packages-repo}).
 * Example: {@code http://localhost:8082/packages/motor-power-v1.zip}.
 *
 * <p>This implements the "Option A" from the open question in the Phase 3 plan:
 * the mock server hosts the ZIP files directly under {@code /packages/…}.
 * In production, AI ConneX would return a signed S3 URL and S3 would host the artifact.
 */
@RestController
@RequestMapping("/packages")
@Slf4j
public class PackageHostingController {

    /** Local directory on disk where ZIP files are stored. Override in application.properties. */
    @Value("${mock.packages.dir:/data/runtime/packages-repo}")
    private String packagesDir;

    /**
     * Downloads a package ZIP by filename.
     *
     * @param filename e.g. {@code motor-power-v1.zip}
     */
    @GetMapping("/{filename}")
    public ResponseEntity<Resource> downloadPackage(@PathVariable String filename) {
        // Basic path traversal guard
        if (filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
            log.warn("[MOCK][packages] Rejected suspicious filename: {}", filename);
            return ResponseEntity.badRequest().build();
        }

        File file = new File(packagesDir, filename);
        if (!file.exists() || !file.isFile()) {
            log.warn("[MOCK][packages] Requested package not found: {}", file.getAbsolutePath());
            return ResponseEntity.notFound().build();
        }

        log.info("[MOCK][packages] Serving package: {} ({} bytes)", filename, file.length());

        Resource resource = new FileSystemResource(file);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(file.length())
                .body(resource);
    }
}
