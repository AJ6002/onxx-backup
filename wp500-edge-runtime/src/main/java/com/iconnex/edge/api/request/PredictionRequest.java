package com.iconnex.edge.api.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PredictionRequest {
    private String deviceId;

    private String timestamp;

    @NotEmpty(message = "Tags map cannot be null or empty")
    private Map<String, Object> tags;
}
