package com.iconnex.edge.api.exception;

import lombok.Getter;
import java.util.List;

@Getter
public class MissingTagsException extends IllegalArgumentException {
    private final List<String> missingTags;

    public MissingTagsException(List<String> missingTags) {
        super("Missing required tags: " + String.join(", ", missingTags));
        this.missingTags = missingTags;
    }
}
