package com.iconnex.edge.api.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class MissingTagsResponse {
    private String error;
    private List<String> missing;
}
