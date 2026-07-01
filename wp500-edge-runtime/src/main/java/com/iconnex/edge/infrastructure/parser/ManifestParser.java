package com.iconnex.edge.infrastructure.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.configuration.Manifest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

@Component
@RequiredArgsConstructor
@Slf4j
public class ManifestParser {

    private final ObjectMapper objectMapper;

    public Manifest parse(Path filePath) throws IOException {
        log.debug("Parsing manifest from path: {}", filePath);
        File file = filePath.toFile();
        if (!file.exists()) {
            throw new IllegalArgumentException("Manifest file does not exist: " + filePath);
        }
        return objectMapper.readValue(file, Manifest.class);
    }
}
