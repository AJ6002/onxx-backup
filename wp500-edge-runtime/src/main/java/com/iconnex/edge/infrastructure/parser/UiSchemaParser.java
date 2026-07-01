package com.iconnex.edge.infrastructure.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.configuration.UiSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

@Component
@RequiredArgsConstructor
@Slf4j
public class UiSchemaParser {

    private final ObjectMapper objectMapper;

    public UiSchema parse(Path filePath) throws IOException {
        log.debug("Parsing UI schema from path: {}", filePath);
        File file = filePath.toFile();
        if (!file.exists()) {
            throw new IllegalArgumentException("UI Schema file does not exist: " + filePath);
        }
        return objectMapper.readValue(file, UiSchema.class);
    }
}
