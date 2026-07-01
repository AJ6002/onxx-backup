package com.iconnex.edge.api.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LoadModelRequest {
    @NotBlank(message = "Download URL cannot be blank")
    private String downloadUrl;

    @NotBlank(message = "Expected checksum cannot be blank")
    private String checksum;
}
