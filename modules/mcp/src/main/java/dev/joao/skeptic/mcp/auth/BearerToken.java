package dev.joao.skeptic.mcp.auth;

import dev.joao.skeptic.core.model.Checks;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * A 256-bit bearer token, base64url-encoded without padding. Never logged.
 *
 * <p>Use {@link TokenIssuer#issue} to create one.
 */
public record BearerToken(String value) {
    private static final int ENCODED_LENGTH = 43; // base64url(32 bytes, 256 bits) without padding

    public BearerToken {
        Checks.require(value.length() == ENCODED_LENGTH && value.matches("[A-Za-z0-9_-]+"), "invalid token format");
    }

    /**
     * Returns the SHA-256 hash of this token for storage.
     * Tokens are stored as hashes, never as raw values.
     */
    public byte[] hash() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            // Hash the text, not the decoded bytes: the last base64 character has unused bits, so decoding would
            // accept several spellings of one token
            return digest.digest(value.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 not available", e);
        }
    }

    /**
     * Never includes the token value in toString or logging.
     * Returns a fixed placeholder.
     */
    @Override
    public String toString() {
        return "[REDACTED]";
    }
}
