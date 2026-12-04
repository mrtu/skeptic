package dev.joao.skeptic.mcp.auth;

import dev.joao.skeptic.core.finding.ReviewScope;
import java.time.Duration;
import java.util.Optional;

/**
 * Issues and validates bearer tokens scoped to review jobs (DESIGN §8).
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
     * Validates a token and returns its scope if valid and not expired.
     *
     * @param token the bearer token to validate
     * @return the review scope if the token is valid and not expired, empty otherwise
     */
    Optional<ReviewScope> validate(BearerToken token);

    /**
     * Revokes a token immediately.
     *
     * @param token the token to revoke
     */
    void revoke(BearerToken token);

    /**
     * Revokes all tokens for a job.
     *
     * @param scope the review scope whose tokens should be revoked
     */
    void revokeAll(ReviewScope scope);
}
