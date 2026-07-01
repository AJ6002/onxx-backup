package com.iconnex.edge.configuration;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RuntimeConfig {
    private Inference inference;
    private Model model;
    private Logging logging;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Inference {
        private Integer intervalSeconds;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Model {
        private String file;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Logging {
        private String level;
    }
}
