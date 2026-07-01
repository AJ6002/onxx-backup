package com.iconnex.edge.infrastructure;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

@Service
@Slf4j
public class FileStorageService {

    public void createDirectory(Path path) throws IOException {
        if (!Files.exists(path)) {
            Files.createDirectories(path);
            log.info("Created directory: {}", path.toAbsolutePath());
        }
    }

    public void deleteFile(Path path) throws IOException {
        if (Files.exists(path)) {
            Files.delete(path);
            log.info("Deleted file: {}", path.toAbsolutePath());
        }
    }

    public void cleanDirectory(Path path) throws IOException {
        if (Files.exists(path)) {
            log.info("Cleaning directory: {}", path.toAbsolutePath());
            Files.walk(path)
                    .sorted(Comparator.reverseOrder())
                    .filter(p -> !p.equals(path))
                    .map(Path::toFile)
                    .forEach(File::delete);
        }
    }

    public void deleteDirectory(Path path) throws IOException {
        if (Files.exists(path)) {
            log.info("Deleting directory recursively: {}", path.toAbsolutePath());
            Files.walk(path)
                    .sorted(Comparator.reverseOrder())
                    .map(Path::toFile)
                    .forEach(File::delete);
        }
    }
}
