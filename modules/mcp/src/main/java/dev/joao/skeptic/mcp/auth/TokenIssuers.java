package dev.joao.skeptic.mcp.auth;

import dev.joao.skeptic.mcp.internal.auth.TokenIssuerImpl;
import java.time.Clock;

/** Factories for {@link TokenIssuer}. */
public final class TokenIssuers {
    private TokenIssuers() {}

    /**
     * An in-memory issuer: 256-bit tokens from {@code SecureRandom}, stored as SHA-256 hashes, valid until they
     * expire or are revoked. Tokens don't survive a restart, which is intended: a job's run ends with the app.
     */
    public static TokenIssuer inMemory(Clock clock) {
        return new TokenIssuerImpl(clock);
    }
}
