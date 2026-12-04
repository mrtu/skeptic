package dev.joao.skeptic.mcp.auth;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.mcp.internal.auth.TokenIssuerImpl;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Tests for token issuing, validation, expiry and revocation. */
class TokenIssuerImplTest {
    private final MutableClock clock = new MutableClock(Instant.parse("2024-01-01T00:00:00Z"));
    private final TokenIssuer issuer = new TokenIssuerImpl(clock);

    @Test
    void issueCreatesValidToken() {
        ReviewScope scope = createScope(1);
        BearerToken token = issuer.issue(scope, Duration.ofHours(1));

        assertNotNull(token);
        assertEquals(43, token.value().length(), "Token should be 43 characters");
        assertTrue(token.value().matches("[A-Za-z0-9_-]+"), "Token should be base64url");
    }

    @Test
    void validateReturnsScopeForValidToken() {
        ReviewScope scope = createScope(1);
        BearerToken token = issuer.issue(scope, Duration.ofHours(1));

        var result = issuer.validate(token);
        assertTrue(result.isPresent());
        assertEquals(scope, result.get());
    }

    @Test
    void validateRejectsUnknownToken() {
        BearerToken fakeToken = new BearerToken("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        var result = issuer.validate(fakeToken);
        assertFalse(result.isPresent(), "Unknown token should be rejected");
    }

    @Test
    void validateRejectsExpiredToken() {
        ReviewScope scope = createScope(1);
        BearerToken token = issuer.issue(scope, Duration.ofMinutes(30));

        clock.advance(Duration.ofMinutes(31));

        var result = issuer.validate(token);
        assertFalse(result.isPresent(), "Expired token should be rejected");
    }

    @Test
    void revokeInvalidatesToken() {
        ReviewScope scope = createScope(1);
        BearerToken token = issuer.issue(scope, Duration.ofHours(1));

        issuer.revoke(token);

        var result = issuer.validate(token);
        assertFalse(result.isPresent(), "Revoked token should be rejected");
    }

    @Test
    void tokenToStringNeverLeaksValue() {
        ReviewScope scope = createScope(1);
        BearerToken token = issuer.issue(scope, Duration.ofHours(1));

        String str = token.toString();
        assertEquals("[REDACTED]", str);
        assertFalse(str.contains(token.value()));
    }

    private ReviewScope createScope(int pr) {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"),
                PrNumber.of(pr),
                CommitSha.of("0000000000000000000000000000000000000001"),
                CommitSha.of("0000000000000000000000000000000000000002"),
                Set.of());
    }
}
