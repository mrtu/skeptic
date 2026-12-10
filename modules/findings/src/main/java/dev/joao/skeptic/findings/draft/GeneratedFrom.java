package dev.joao.skeptic.findings.draft;

import java.time.Instant;

/**
 * The review file a draft's agent parts were generated from.
 *
 * @param sha256 of the file's bytes, lowercase hex
 */
public record GeneratedFrom(String sha256, Instant at) {
    public GeneratedFrom {
        if (!sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("not a SHA-256: " + sha256);
        }
    }
}
