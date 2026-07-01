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
public class IoMap {
    private List<InputMapping> inputs;
    private List<OutputMapping> outputs;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class InputMapping {
        private String feature;
        private String source;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OutputMapping {
        private String name;
        private String target;
    }
}
