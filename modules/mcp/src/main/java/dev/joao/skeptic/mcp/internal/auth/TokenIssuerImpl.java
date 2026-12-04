package dev.joao.skeptic.mcp.internal.auth;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Token issuer that stores SHA-256 hashes of tokens, never the raw tokens.
 * Constant-time lookup via hash table.
 */
public final class TokenIssuerImpl implements TokenIssuer {
    private final Clock clock;
    private final SecureRandom random;
    private final ConcurrentMap<TokenHash, TokenEntry> tokens;

    public TokenIssuerImpl(Clock clock) {
        this.clock = clock;
        this.random = new SecureRandom();
        this.tokens = new ConcurrentHashMap<>();
    }

    @Override
    public BearerToken issue(ReviewScope scope, Duration validity) {
        byte[] tokenBytes = new byte[32]; // 256 bits
        random.nextBytes(tokenBytes);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        BearerToken token = new BearerToken(encoded);

        TokenHash hash = new TokenHash(token.hash());
        Instant expiresAt = clock.instant().plus(validity);
        tokens.put(hash, new TokenEntry(scope, expiresAt));

        return token;
    }

    @Override
    public Optional<ReviewScope> validate(BearerToken token) {
        TokenHash hash = new TokenHash(token.hash());
        TokenEntry entry = tokens.get(hash);

        if (entry == null) {
            return Optional.empty();
        }

        Instant now = clock.instant();
        if (now.isAfter(entry.expiresAt)) {
            tokens.remove(hash);
            return Optional.empty();
        }

        return Optional.of(entry.scope);
    }

    @Override
    public void revoke(BearerToken token) {
        TokenHash hash = new TokenHash(token.hash());
        tokens.remove(hash);
    }

    @Override
    public void revokeAll(ReviewScope scope) {
        tokens.entrySet().removeIf(e -> e.getValue().scope.job().equals(scope.job()));
    }

    private static final class TokenHash {
        private final byte[] value;

        TokenHash(byte[] value) {
            this.value = value;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof TokenHash other && Arrays.equals(value, other.value);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(value);
        }
    }

    private record TokenEntry(ReviewScope scope, Instant expiresAt) {}
}
