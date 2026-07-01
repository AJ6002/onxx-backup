package com.iconnex.edge.configuration;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Manifest {
    private String schemaVersion; // e.g., "1.0" (future-proofing)
    private String packageId;
    private String version;
    private String runtimeVersion;
    private String modelVersion;
    private String modelFile;
    private String modelType;
    private String createdBy;
    private String createdDate;
    private Integer onnxOpset;
    private List<ManifestFile> files;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ManifestFile {
        private String name;
        private String sha256;
    }
}

