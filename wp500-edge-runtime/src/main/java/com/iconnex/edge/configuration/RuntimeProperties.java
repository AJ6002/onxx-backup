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

    @Data
    public static class Runtime {
        private String workspaceRoot = "/data/runtime";
    }

    @Data
    public static class Security {
        private SignatureVerification signatureVerification = new SignatureVerification();

        @Data
        public static class SignatureVerification {
            /** Set true to enforce ZIP signature checking before extraction. */
            private boolean enabled = false;
            /** Absolute path to the RSA public key PEM file used for verification. */
            private String publicKeyPath = "";
        }
    }

    // Convenience helpers —————————————————————————————————————————————————
    public String getWorkspaceRoot() {
        return runtime.getWorkspaceRoot();
    }
}
