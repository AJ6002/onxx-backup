package com.iconnex.edge.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.nio.file.Path;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EdgePackage {
    private ModelVersion version;
    private Path extractionPath;
    private boolean active;
}
