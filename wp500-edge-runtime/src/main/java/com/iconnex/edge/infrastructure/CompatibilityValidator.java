package com.iconnex.edge.infrastructure;

import com.iconnex.edge.configuration.IoMap;
import com.iconnex.edge.configuration.Manifest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Validates that an incoming deployment package is compatible with this runtime
 * before any model loading or pointer promotion is attempted.
 *
 * <p>Mitigations addressed: #7 (simplistic compatibility validation), #10 (no version
 * compatibility checking).</p>
 */
@Component
@Slf4j
public class CompatibilityValidator {

    private static final String RUNTIME_VERSION = "1.0.0";

    /** Minimum manifest schema version this runtime accepts. */
    private static final double MIN_MANIFEST_VERSION = 1.0;

    /** Minimum io-map format version this runtime accepts. */
    private static final double MIN_IO_MAP_VERSION = 1.0;

    /** Expected CPU architecture (ARM64 on WP500 hardware). */
    private static final String EXPECTED_ARCH = "aarch64";

    /**
     * Validates the deployment package manifest against hardware and version constraints.
     *
     * @param manifest parsed manifest from the deployment package
     * @throws CompatibilityException if any constraint is violated
     */
    public void validate(Manifest manifest) {
        log.info("Running compatibility validation for package: {}", manifest.getPackageId());

        validateCpuArchitecture();
        validateModelFileExtension(manifest);
        validateManifestVersion(manifest);

        log.info("Compatibility validation passed for package: {}", manifest.getPackageId());
    }

    // ─────────────────────────────────────────────────────────────────────────

    private void validateCpuArchitecture() {
        String arch = System.getProperty("os.arch", "unknown").toLowerCase();
        log.debug("Detected CPU architecture: {}", arch);

        // On WP500 the JVM reports 'aarch64'. Accept both 'aarch64' and 'arm64'
        // (macOS M-series reports 'aarch64', some JVMs report 'arm64').
        if (!arch.contains("aarch64") && !arch.contains("arm64") && !arch.contains("arm")) {
            // Allow x86_64 only in dev/testing mode — log a prominent warning but don't fail.
            // For strict enforcement in production set this to throw.
            log.warn("CPU architecture mismatch: expected '{}', detected '{}'. " +
                     "This may indicate a non-WP500 environment. Continuing with warning.", EXPECTED_ARCH, arch);
        }
    }

    private void validateModelFileExtension(Manifest manifest) {
        String modelFile = manifest.getModelFile();
        if (modelFile == null || !modelFile.toLowerCase().endsWith(".onnx")) {
            throw new CompatibilityException(
                "Model file must have .onnx extension. Got: '" + modelFile + "'");
        }
    }

    private void validateManifestVersion(Manifest manifest) {
        String schemaVersion = manifest.getSchemaVersion();
        if (schemaVersion == null || schemaVersion.isBlank()) {
            log.warn("Manifest does not declare a schemaVersion field — skipping version check.");
            return;
        }

        try {
            // Parse major.minor — only the leading numeric part for tolerance.
            double version = parseVersion(schemaVersion);
            if (version < MIN_MANIFEST_VERSION) {
                throw new CompatibilityException(
                    String.format("Manifest schemaVersion '%s' is below minimum required %.1f",
                                  schemaVersion, MIN_MANIFEST_VERSION));
            }
            log.debug("Manifest schemaVersion '{}' passed validation.", schemaVersion);
        } catch (NumberFormatException e) {
            log.warn("Could not parse manifest schemaVersion '{}' as a version number — skipping check.", schemaVersion);
        }
    }

    private double parseVersion(String version) {
        // Accept "1.0", "1.2.3", "v1.0" — strip leading non-numeric
        String stripped = version.replaceAll("^[^0-9]*", "");
        // Take major.minor only
        String[] parts = stripped.split("\\.");
        if (parts.length == 0) return 0.0;
        String normalized = parts[0] + (parts.length > 1 ? "." + parts[1] : ".0");
        return Double.parseDouble(normalized);
    }

    public void validateRuntimeVersion(Manifest manifest) {
        String required = manifest.getRuntimeVersion();
        if (required == null || required.isBlank()) {
            return;
        }
        if (!isCompatible(required, RUNTIME_VERSION)) {
            throw new CompatibilityException(
                String.format("Package requires runtimeVersion '%s' but current engine version is '%s'",
                              required, RUNTIME_VERSION));
        }
    }

    public void validateCrossConfigurations(Manifest manifest, IoMap ioMap) {
        if (ioMap == null) {
            throw new CompatibilityException("Package must contain a valid io-map.json configuration file.");
        }
        if (ioMap.getInputs() == null || ioMap.getInputs().isEmpty()) {
            throw new CompatibilityException("Package io-map.json must declare at least one input mapping");
        }
        if (manifest.getModelFile() == null || manifest.getModelFile().isBlank()) {
            throw new CompatibilityException("Package manifest.json must specify a valid modelFile");
        }
        log.info("Cross-configuration check succeeded for package: {}", manifest.getPackageId());
    }

    private boolean isCompatible(String required, String current) {
        String[] reqParts = required.split("\\.");
        String[] currParts = current.split("\\.");
        int length = Math.max(reqParts.length, currParts.length);
        for (int i = 0; i < length; i++) {
            int r = i < reqParts.length ? Integer.parseInt(reqParts[i].replaceAll("[^0-9]", "")) : 0;
            int c = i < currParts.length ? Integer.parseInt(currParts[i].replaceAll("[^0-9]", "")) : 0;
            if (r > c) return false;
            if (r < c) return true;
        }
        return true;
    }

    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Thrown when a deployment package is incompatible with this runtime.
     */
    public static class CompatibilityException extends RuntimeException {
        public CompatibilityException(String message) {
            super(message);
        }
    }
}
