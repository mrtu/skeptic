package dev.joao.skeptic.mcp.auth;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import java.time.Duration;
import java.util.Optional;

/**
 * Issues and validates bearer tokens scoped to review jobs (DESIGN §8), to one finding of an ask job (THR §2.3) or to
 * one PR of an explain job (AI-9). A token resolves to the kind it was issued for and only to it: {@link #validate}
 * answers review tokens only, {@link #validateAsk} ask tokens only and {@link #validateExplain} explain tokens only.
 *
 * <p>Implementation: {@code TokenIssuerImpl}. Fake: in-memory test fixture.
 */
public interface TokenIssuer {
    /**
     * Issues a new bearer token for a review scope, valid for the given duration.
     *
     * @param scope the review scope this token authorizes
     * @param validity how long the token remains valid
     * @return a fresh 256-bit bearer token
     */
    BearerToken issue(ReviewScope scope, Duration validity);

    /**
     * Validates a review token and returns its scope if valid and not expired.
     *
     * @param token the bearer token to validate
     * @return the review scope if the token is a review token, valid and not expired, empty otherwise. Empty for an
     *     ask token
     */
    Optional<ReviewScope> validate(BearerToken token);

    /**
     * Revokes a token immediately, of either kind.
     *
     * @param token the token to revoke
     */
    void revoke(BearerToken token);

    /**
     * Revokes all review tokens for a job.
     *
     * @param scope the review scope whose tokens should be revoked
     */
    void revokeAll(ReviewScope scope);

    /**
     * Issues a new bearer token for one finding of an ask job, valid for the given duration. It resolves to
     * {@code scope} only through {@link #validateAsk} and {@link #resolve}.
     *
     * <p>The default refuses: an issuer written before ask jobs issues review tokens only.
     *
     * @throws UnsupportedOperationException when this issuer issues review tokens only
     */
    default BearerToken issueAsk(AskScope scope, Duration validity) {
        throw new UnsupportedOperationException("this issuer issues review tokens only");
    }

    /**
     * Validates an ask token and returns its scope if valid and not expired. Empty for a review token.
     *
     * <p>The default answers empty: an issuer that issues no ask tokens knows none.
     */
    default Optional<AskScope> validateAsk(BearerToken token) {
        return Optional.empty();
    }

    /**
     * What a valid, unexpired token authorises, of either kind. For the transport, which serves each kind its own
     * tool set.
     */
    default Optional<TokenScope> resolve(BearerToken token) {
        Optional<TokenScope> review = validate(token).map(TokenScope.Review::new);
        if (review.isPresent()) {
            return review;
        }
        Optional<TokenScope> ask = validateAsk(token).map(TokenScope.Ask::new);
        return ask.isPresent() ? ask : validateExplain(token).map(TokenScope.Explain::new);
    }

    /**
     * Issues a new bearer token for one PR of an explain job (AI-9), valid for the given duration. It resolves to
     * {@code scope} only through {@link #validateExplain} and {@link #resolve}.
     *
     * <p>The default refuses: an issuer written before explain jobs issues none.
     *
     * @throws UnsupportedOperationException when this issuer issues no explain tokens
     */
    default BearerToken issueExplain(ExplainScope scope, Duration validity) {
        throw new UnsupportedOperationException("this issuer issues no explain tokens");
    }

    /**
     * Validates an explain token and returns its scope if valid and not expired. Empty for a review or ask token.
     *
     * <p>The default answers empty: an issuer that issues no explain tokens knows none.
     */
    default Optional<ExplainScope> validateExplain(BearerToken token) {
        return Optional.empty();
    }

    /**
     * Revokes every explain token of the scope's job, for the job's end however it ends.
     *
     * @throws UnsupportedOperationException when this issuer issues no explain tokens
     */
    default void revokeExplain(ExplainScope scope) {
        throw new UnsupportedOperationException("this issuer issues no explain tokens");
    }

    /**
     * Revokes every ask token of the scope's job, for the job's end however it ends (THR §7).
     *
     * @throws UnsupportedOperationException when this issuer issues review tokens only
     */
    default void revokeAsk(AskScope scope) {
        throw new UnsupportedOperationException("this issuer issues review tokens only");
    }
}
