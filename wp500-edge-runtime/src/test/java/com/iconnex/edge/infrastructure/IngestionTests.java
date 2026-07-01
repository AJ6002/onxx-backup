package com.iconnex.edge.infrastructure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class IngestionTests {

    @Autowired
    private ChecksumValidator checksumValidator;

    @Autowired
    private PackageExtractor packageExtractor;

    @Autowired
    private FileStorageService fileStorageService;

    @Test
    public void testChecksumSuccess(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("test.txt");
        Files.writeString(file, "hello-wp500-runtime");

        // SHA-256 for "hello-wp500-runtime"
        String expectedHash = "3df450307d040670d17dd3a42066aaca292515170d902141265509af34ac478d";

        String calculated = checksumValidator.calculateSha256(file);
        assertEquals(expectedHash, calculated);

        assertDoesNotThrow(() -> checksumValidator.validateSha256(file, expectedHash));
    }

    @Test
    public void testChecksumFailure(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("test.txt");
        Files.writeString(file, "hello-wp500-runtime");

        String incorrectHash = "3df450307d040670d17dd3a42066aaca292515170d902141265509af34ac478f"; // Mismatched last char

        assertThrows(IOException.class, () -> checksumValidator.validateSha256(file, incorrectHash));
    }

    @Test
    public void testPackageExtractorSuccess(@TempDir Path tempDir) throws IOException {
        Path zipFile = tempDir.resolve("package.zip");
        createZipArchive(zipFile, "test-file.txt", "extracted-content");

        Path extractDir = tempDir.resolve("extracted");
        assertDoesNotThrow(() -> packageExtractor.extract(zipFile, extractDir));

        Path extractedFile = extractDir.resolve("test-file.txt");
        assertTrue(Files.exists(extractedFile));
        assertEquals("extracted-content", Files.readString(extractedFile));
    }

    @Test
    public void testPackageExtractorZipSlip(@TempDir Path tempDir) throws IOException {
        Path zipFile = tempDir.resolve("slip.zip");
        // Create an entry attempting to write outside the extraction directory
        createZipArchive(zipFile, "../slip.txt", "malicious-content");

        Path extractDir = tempDir.resolve("extracted");
        assertThrows(IOException.class, () -> packageExtractor.extract(zipFile, extractDir));

        Path slippedFile = tempDir.resolve("slip.txt");
        assertFalse(Files.exists(slippedFile));
    }

    @Test
    public void testFileStorageServiceClean(@TempDir Path tempDir) throws IOException {
        Path targetDir = tempDir.resolve("clean-me");
        fileStorageService.createDirectory(targetDir);

        Path file1 = targetDir.resolve("file1.txt");
        Files.writeString(file1, "data");

        assertTrue(Files.exists(file1));

        fileStorageService.cleanDirectory(targetDir);

        assertTrue(Files.exists(targetDir));
        assertFalse(Files.exists(file1));
    }

    @Test
    public void testMockArtifactClientPipeline(@TempDir Path tempDir) throws IOException {
        // Prepare file to download
        Path sourceFile = tempDir.resolve("source.zip");
        createZipArchive(sourceFile, "config.json", "{}");

        // Calculate expected hash
        String hash = checksumValidator.calculateSha256(sourceFile);

        // Simple local mock of ArtifactClient
        ArtifactClient mockClient = (url, target) -> Files.copy(Path.of(url), target);

        // 1. Download
        Path downloadedZip = tempDir.resolve("downloaded.zip");
        mockClient.download(sourceFile.toAbsolutePath().toString(), downloadedZip);
        assertTrue(Files.exists(downloadedZip));

        // 2. Verify
        assertDoesNotThrow(() -> checksumValidator.validateSha256(downloadedZip, hash));

        // 3. Extract
        Path extractDir = tempDir.resolve("pipeline-extracted");
        packageExtractor.extract(downloadedZip, extractDir);
        assertTrue(Files.exists(extractDir.resolve("config.json")));

        // 4. Cleanup
        fileStorageService.deleteFile(downloadedZip);
        assertFalse(Files.exists(downloadedZip));
    }

    private void createZipArchive(Path zipFile, String entryName, String content) throws IOException {
        try (OutputStream os = Files.newOutputStream(zipFile);
             ZipOutputStream zos = new ZipOutputStream(os)) {
            ZipEntry entry = new ZipEntry(entryName);
            zos.putNextEntry(entry);
            zos.write(content.getBytes());
            zos.closeEntry();
        }
    }
}
