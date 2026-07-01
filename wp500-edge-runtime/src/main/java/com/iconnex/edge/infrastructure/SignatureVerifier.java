package com.iconnex.edge.infrastructure;

import com.iconnex.edge.configuration.RuntimeProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Verifies the RSA/SHA-256 signature of a ZIP package archive BEFORE it is
 * extracted onto disk, preventing path-traversal and tampered payload execution.
 *
 * <p>The verifier expects a detached signature file co-located with the ZIP:
 * {@code <zipPath>.sig} — a Base64-encoded RSA-SHA256 signature of the raw ZIP bytes.</p>
 *
 * <p>Mitigations addressed: #8 (signature too late), #9 (hardcoded key path).</p>
 *
 * <p>When {@code wp500.security.signature-verification.enabled} is {@code false} this
 * class is a no-op and logs a single warning at startup.</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SignatureVerifier {

    private final RuntimeProperties runtimeProperties;

    /**
     * Verifies the ZIP archive at {@code zipPath} using the co-located {@code .sig} file
     * and the configured RSA public key. Call this BEFORE calling {@link PackageExtractor}.
     *
     * @param zipPath path to the downloaded ZIP archive
     * @throws IOException              if the signature file or public key cannot be read
     * @throws SignatureVerificationException if the signature is invalid or verification fails
     */
    public void verify(Path zipPath) throws IOException {
        RuntimeProperties.Security.SignatureVerification cfg =
                runtimeProperties.getSecurity().getSignatureVerification();

        if (!cfg.isEnabled()) {
            log.debug("Signature verification is DISABLED — skipping check for: {}", zipPath.getFileName());
            return;
        }

        String publicKeyPath = cfg.getPublicKeyPath();
        if (publicKeyPath == null || publicKeyPath.isBlank()) {
            throw new SignatureVerificationException(
                "Signature verification is enabled but wp500.security.signature-verification.public-key-path is not configured.");
        }

        Path sigPath = Paths.get(zipPath.toString() + ".sig");
        if (!Files.exists(sigPath)) {
            throw new SignatureVerificationException(
                "Signature file not found: " + sigPath + ". Cannot verify package integrity.");
        }

        log.info("Verifying package signature for: {} using key: {}", zipPath.getFileName(), publicKeyPath);

        try {
            PublicKey publicKey = loadPublicKey(Paths.get(publicKeyPath));
            byte[] signatureBytes = loadSignatureBytes(sigPath);
            byte[] zipBytes = Files.readAllBytes(zipPath);

            Signature rsaVerifier = Signature.getInstance("SHA256withRSA");
            rsaVerifier.initVerify(publicKey);
            rsaVerifier.update(zipBytes);

            boolean valid = rsaVerifier.verify(signatureBytes);
            if (!valid) {
                throw new SignatureVerificationException(
                    "Package signature verification FAILED for: " + zipPath.getFileName() +
                    ". The package may have been tampered with.");
            }

            log.info("Signature verification PASSED for: {}", zipPath.getFileName());

        } catch (GeneralSecurityException e) {
            throw new SignatureVerificationException(
                "Cryptographic error during signature verification: " + e.getMessage(), e);
        }
    }

    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Loads an RSA public key from a PEM-encoded X.509 file.
     * Supports both raw Base64 DER and PEM-wrapped (with -----BEGIN PUBLIC KEY----- headers).
     */
    private PublicKey loadPublicKey(Path keyPath) throws IOException, GeneralSecurityException {
        String keyContent = Files.readString(keyPath)
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");

        byte[] decoded = Base64.getDecoder().decode(keyContent);
        X509EncodedKeySpec keySpec = new X509EncodedKeySpec(decoded);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        return keyFactory.generatePublic(keySpec);
    }

    /**
     * Reads a detached signature file. The file is expected to contain either raw binary
     * signature bytes, or a Base64-encoded string of those bytes (auto-detected).
     */
    private byte[] loadSignatureBytes(Path sigPath) throws IOException {
        byte[] rawBytes = Files.readAllBytes(sigPath);

        // Heuristic: if the file contains only printable ASCII chars it is likely Base64-encoded.
        String content = new String(rawBytes).trim();
        if (content.matches("[A-Za-z0-9+/=\\n\\r]+")) {
            try {
                return Base64.getDecoder().decode(content.replaceAll("\\s", ""));
            } catch (IllegalArgumentException ignored) {
                // Fall through to raw bytes if Base64 decode fails.
            }
        }
        return rawBytes;
    }

    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Thrown when the package signature is absent, invalid, or cannot be verified.
     */
    public static class SignatureVerificationException extends RuntimeException {
        public SignatureVerificationException(String message) {
            super(message);
        }
        public SignatureVerificationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
