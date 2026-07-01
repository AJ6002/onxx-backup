package com.iconnex.edge.infrastructure;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Component
@Slf4j
public class PackageExtractor {

    public void extract(Path zipFilePath, Path targetDir) throws IOException {
        log.info("Extracting package: {} to destination: {}", zipFilePath, targetDir);

        if (!Files.exists(zipFilePath)) {
            throw new IllegalArgumentException("ZIP file does not exist: " + zipFilePath);
        }

        Files.createDirectories(targetDir);
        Path targetDirResolved = targetDir.toAbsolutePath().normalize();

        try (InputStream is = Files.newInputStream(zipFilePath);
             ZipInputStream zis = new ZipInputStream(is)) {

            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                // Zip Slip Protection
                Path entryPath = targetDirResolved.resolve(entry.getName()).toAbsolutePath().normalize();
                if (!entryPath.startsWith(targetDirResolved)) {
                    throw new IOException("Malformed ZIP entry detected (Zip Slip): " + entry.getName());
                }

                if (entry.isDirectory()) {
                    Files.createDirectories(entryPath);
                } else {
                    // Create parent directories if they don't exist
                    if (entryPath.getParent() != null) {
                        Files.createDirectories(entryPath.getParent());
                    }
                    // Extract entry
                    Files.copy(zis, entryPath, StandardCopyOption.REPLACE_EXISTING);
                }
                zis.closeEntry();
            }
        }
        log.info("Successfully extracted package into {}", targetDir);
    }
}
