package dev.joao.skeptic.mcp.auth;

import dev.joao.skeptic.mcp.internal.auth.TokenIssuerImpl;
import java.util.function.LongSupplier;

/** Factories for {@link TokenIssuer}. */
public final class TokenIssuers {
    private TokenIssuers() {}

    /**
     * An in-memory issuer: 256-bit tokens from {@code SecureRandom}, stored as SHA-256 hashes, valid until they
     * expire or are revoked. Tokens don't survive a restart, which is intended: a job's run ends with the app.
     *
     * <p>Validity is measured on {@link System#nanoTime()}, the source the runner measures a run's maximum duration
     * on, never on the wall clock: after the Mac sleeps, a run and its token are both still within their time (X4-1).
     */
    public static TokenIssuer inMemory() {
        return inMemory(System::nanoTime);
    }

    /** An in-memory issuer whose validity is measured on {@code nanos}, a monotonic source, for tests. */
    public static TokenIssuer inMemory(LongSupplier nanos) {
        return new TokenIssuerImpl(nanos);
    }
}
