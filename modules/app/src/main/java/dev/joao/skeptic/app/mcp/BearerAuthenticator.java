package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Resolves the {@code Authorization} header of an MCP request to the job's {@link ReviewScope} (DESIGN §8).
 *
 * <p>Exactly one header, scheme {@code Bearer} (any case), one space, and a 43 character base64url token. Anything
 * else, and any token the issuer doesn't know (never issued, expired or revoked), resolves to nothing. The outcome
 * says only which of those broad cases applied, for the server log. The token value never leaves this class.
 */
public final class BearerAuthenticator {

    private static final String SCHEME = "Bearer ";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final TokenIssuer issuer;

    public BearerAuthenticator(TokenIssuer issuer) {
        this.issuer = issuer;
    }

    /** What the server logs about a refused request. Never sent to the caller. */
    public enum Refusal {
        MISSING,
        MALFORMED,
        NOT_VALID
    }

    /** Either the scope of a valid token or the reason for refusing it. */
    public record Outcome(Optional<ReviewScope> scope, Optional<Refusal> refusal) {
        static Outcome accepted(ReviewScope scope) {
            return new Outcome(Optional.of(scope), Optional.empty());
        }

        static Outcome refused(Refusal refusal) {
            return new Outcome(Optional.empty(), Optional.of(refusal));
        }
    }

    /**
     * Resolves the request's {@code Authorization} headers to a scope or a refusal.
     *
     * @param authorizationHeaders every {@code Authorization} header value of the request, in order
     */
    public Outcome authenticate(List<String> authorizationHeaders) {
        if (authorizationHeaders.isEmpty()) {
            return Outcome.refused(Refusal.MISSING);
        }
        if (authorizationHeaders.size() != 1) {
            return Outcome.refused(Refusal.MALFORMED);
        }
        String header = authorizationHeaders.getFirst();
        if (header.length() != SCHEME.length() + 43 || !header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
            return Outcome.refused(Refusal.MALFORMED);
        }
        String value = header.substring(SCHEME.length());
        if (!TOKEN.matcher(value).matches()) {
            return Outcome.refused(Refusal.MALFORMED);
        }
        return issuer.validate(new BearerToken(value))
                .map(Outcome::accepted)
                .orElseGet(() -> Outcome.refused(Refusal.NOT_VALID));
    }
}
