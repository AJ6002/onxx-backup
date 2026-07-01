package com.iconnex.edge.infrastructure;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

@Component
@Slf4j
public class ChecksumValidator {

    public void validateSha256(Path filePath, String expectedHash) throws IOException {
        log.info("Validating SHA-256 for file: {} against expected: {}", filePath, expectedHash);
        
        if (expectedHash == null || expectedHash.isBlank()) {
            throw new IllegalArgumentException("Expected hash must not be null or blank");
        }
        
        String calculated = calculateSha256(filePath);
        if (!calculated.equalsIgnoreCase(expectedHash.trim())) {
            log.error("Checksum mismatch for {}. Calculated: {}, Expected: {}", filePath, calculated, expectedHash);
            throw new IOException("Checksum mismatch: expected " + expectedHash + " but calculated " + calculated);
        }
        
        log.info("Checksum validation succeeded for {}", filePath);
    }

    public String calculateSha256(Path filePath) throws IOException {
        if (!Files.exists(filePath)) {
            throw new IllegalArgumentException("File does not exist: " + filePath);
        }

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream is = Files.newInputStream(filePath)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            byte[] hashBytes = digest.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : hashBytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 algorithm not available", e);
        }
    }
}
