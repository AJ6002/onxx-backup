package com.iconnex.edge.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModelVersion {
    private String packageId;
    private String packageVersion;
    private String modelVersionId;
    private String checksum;
}
