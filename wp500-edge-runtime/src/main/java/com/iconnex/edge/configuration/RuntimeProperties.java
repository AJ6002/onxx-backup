package com.iconnex.edge.configuration;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "wp500")
@Data
public class RuntimeProperties {

    private Runtime runtime = new Runtime();
    private Security security = new Security();
    private Storage storage = new Storage();
    private ControlPlane controlPlane = new ControlPlane();

    @Data
    public static class Runtime {
        private String workspaceRoot = "/data/runtime";
        private int minimumFreeMemoryMB = 150;
        private boolean deploymentLock = true;
        private int heartbeatIntervalSeconds = 10;
    }

    @Data
    public static class Security {
        private SignatureVerification signatureVerification = new SignatureVerification();
        private boolean verifyChecksum = true;

        @Data
        public static class SignatureVerification {
            /** Set true to enforce ZIP signature checking before extraction. */
            private boolean enabled = false;
            /** Absolute path to the RSA public key PEM file used for verification. */
            private String publicKeyPath = "";
        }
    }

    @Data
    public static class Storage {
        private String downloadDirectory = "/data/runtime/downloads";
        private String packageDirectory = "/data/runtime/packages";
    }

    @Data
    public static class ControlPlane {
        private String baseUrl = "http://localhost:8082";
        private String apiKey = "demo-key";
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 30000;
    }

    // Convenience helpers —————————————————————————————————————————————————
    public String getWorkspaceRoot() {
        return runtime.getWorkspaceRoot();
    }
}
