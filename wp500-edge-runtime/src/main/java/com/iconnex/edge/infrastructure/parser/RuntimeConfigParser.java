package com.iconnex.edge.infrastructure.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iconnex.edge.configuration.RuntimeConfig;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

@Component
public class RuntimeConfigParser {

    private final ObjectMapper yamlObjectMapper;

    public RuntimeConfigParser(@Qualifier("yamlObjectMapper") ObjectMapper yamlObjectMapper) {
        this.yamlObjectMapper = yamlObjectMapper;
    }

    public RuntimeConfig parse(Path filePath) throws IOException {
        File file = filePath.toFile();
        if (!file.exists()) {
            throw new IllegalArgumentException("Runtime Config file does not exist: " + filePath);
        }
        return yamlObjectMapper.readValue(file, RuntimeConfig.class);
    }
}
