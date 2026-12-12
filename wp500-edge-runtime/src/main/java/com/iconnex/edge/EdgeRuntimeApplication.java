package com.iconnex.edge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableConfigurationProperties
@EnableScheduling
@org.springframework.retry.annotation.EnableRetry
public class EdgeRuntimeApplication {
    public static void main(String[] args) {
        // Redirect java.io.tmpdir to workspace tmp folder to avoid OOM/crashes on full /tmp partitions
        String rootDir = System.getProperty("wp500.runtime.workspace-root");
        if (rootDir == null) {
            rootDir = System.getenv("WP500_RUNTIME_WORKSPACE_ROOT");
        }
        if (rootDir == null) {
            rootDir = "/data/runtime"; // default fallback
        }
        
        String tmpDir = rootDir + (rootDir.endsWith("/") || rootDir.endsWith("\\") ? "" : "/") + "tmp";
        java.io.File tmpFile = new java.io.File(tmpDir);
        try {
            if (!tmpFile.exists()) {
                tmpFile.mkdirs();
            }
            System.setProperty("java.io.tmpdir", tmpFile.getAbsolutePath());
            System.out.println("[STARTUP] Redirected java.io.tmpdir to: " + tmpFile.getAbsolutePath());
        } catch (Exception e) {
            System.err.println("[STARTUP] Failed to redirect java.io.tmpdir: " + e.getMessage());
        }

        String extConfig = rootDir + (rootDir.endsWith("/") || rootDir.endsWith("\\") ? "" : "/") + "runtime-config.yaml";
        if (new java.io.File(extConfig).exists()) {
            System.setProperty("spring.config.additional-location", "file:" + extConfig);
            System.out.println("[CONFIG] Programmatically registered additional configuration from: " + extConfig);
        }
        SpringApplication.run(EdgeRuntimeApplication.class, args);
    }
}
