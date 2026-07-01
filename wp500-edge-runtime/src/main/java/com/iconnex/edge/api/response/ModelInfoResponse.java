package com.iconnex.edge.api.response;

import com.iconnex.edge.domain.RuntimeState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ModelInfoResponse {
    private String packageId;
    private String version;
    private String modelFile;
    private RuntimeState runtimeState;
    private boolean loaded;
}
