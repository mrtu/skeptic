package dev.joao.skeptic.mcp.internal.auth;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenScope;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

/**
 * Token issuer that stores SHA-256 hashes of tokens, never the raw tokens. Constant-time lookup via hash table.
 *
 * <p>Each token is stored with the one {@link TokenScope} it was issued for, a review's, an ask's or an explanation's, so a token
 * resolves to one kind only (THR §2.3).
 *
 * <p>Validity is measured on a monotonic source in nanoseconds, the one the runner measures a run's maximum duration
 * on ({@code System.nanoTime()} in the app), not on the wall clock (X4-1). On macOS that source stops while the Mac
 * sleeps, so a run that is paused by sleep keeps its token for as long as it keeps its own deadline.
 */
public final class TokenIssuerImpl implements TokenIssuer {
    private final LongSupplier nanos;
    private final SecureRandom random;
    private final ConcurrentMap<TokenHash, TokenEntry> tokens;

    /** @param nanos a monotonic source of nanoseconds, only differences of which are meaningful */
    public TokenIssuerImpl(LongSupplier nanos) {
        this.nanos = nanos;
        this.random = new SecureRandom();
        this.tokens = new ConcurrentHashMap<>();
    }

    @Override
    public BearerToken issue(ReviewScope scope, Duration validity) {
        return store(new TokenScope.Review(scope), validity);
    }

    @Override
    public BearerToken issueAsk(AskScope scope, Duration validity) {
        return store(new TokenScope.Ask(scope), validity);
    }

    @Override
    public BearerToken issueExplain(ExplainScope scope, Duration validity) {
        return store(new TokenScope.Explain(scope), validity);
    }

    @Override
    public Optional<ExplainScope> validateExplain(BearerToken token) {
        return resolve(token).filter(TokenScope.Explain.class::isInstance).map(s -> ((TokenScope.Explain) s).scope());
    }

    @Override
    public void revokeExplain(ExplainScope scope) {
        tokens.entrySet()
                .removeIf(e -> e.getValue().scope instanceof TokenScope.Explain x
                        && x.scope().job().equals(scope.job()));
    }

    private BearerToken store(TokenScope scope, Duration validity) {
        byte[] tokenBytes = new byte[32]; // 256 bits
        random.nextBytes(tokenBytes);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        BearerToken token = new BearerToken(encoded);

        TokenHash hash = new TokenHash(token.hash());
        tokens.put(hash, new TokenEntry(scope, nanos.getAsLong(), saturatedNanos(validity)));

        return token;
    }

    @Override
    public Optional<ReviewScope> validate(BearerToken token) {
        return resolve(token).filter(TokenScope.Review.class::isInstance).map(s -> ((TokenScope.Review) s).scope());
    }

    @Override
    public Optional<AskScope> validateAsk(BearerToken token) {
        return resolve(token).filter(TokenScope.Ask.class::isInstance).map(s -> ((TokenScope.Ask) s).scope());
    }

    @Override
    public Optional<TokenScope> resolve(BearerToken token) {
        TokenHash hash = new TokenHash(token.hash());
        TokenEntry entry = tokens.get(hash);

        if (entry == null) {
            return Optional.empty();
        }

        // Differences only, so a source that wraps past Long.MAX_VALUE still compares right
        long elapsed = nanos.getAsLong() - entry.issuedAt;
        if (elapsed > entry.validity) {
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
        tokens.entrySet()
                .removeIf(e -> e.getValue().scope instanceof TokenScope.Review r
                        && r.scope().job().equals(scope.job()));
    }

    @Override
    public void revokeAsk(AskScope scope) {
        tokens.entrySet()
                .removeIf(e -> e.getValue().scope instanceof TokenScope.Ask a
                        && a.scope().job().equals(scope.job()));
    }

    /** The validity in nanoseconds, {@link Long#MAX_VALUE} for one too long to count in a {@code long}. */
    private static long saturatedNanos(Duration validity) {
        try {
            return validity.toNanos();
        } catch (ArithmeticException e) {
            return validity.isNegative() ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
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

    /**
     * @param scope what the token authorises, of one kind
     * @param issuedAt the monotonic source's reading at issue
     * @param validity how many nanoseconds after {@code issuedAt} the token is still accepted
     */
    private record TokenEntry(TokenScope scope, long issuedAt, long validity) {}
}
