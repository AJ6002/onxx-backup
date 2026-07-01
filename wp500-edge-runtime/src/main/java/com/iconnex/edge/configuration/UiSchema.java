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
public class UiSchema {
    private String title;
    private List<Widget> widgets;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Widget {
        private String name;
        private String unit;
        private String field;
    }
}
