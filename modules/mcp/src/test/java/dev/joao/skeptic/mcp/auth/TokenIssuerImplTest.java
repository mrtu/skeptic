package dev.joao.skeptic.mcp.auth;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.mcp.internal.auth.TokenIssuerImpl;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Tests for token issuing, validation, expiry and revocation. */
class TokenIssuerImplTest {
    // A monotonic source near the end of the long range, so a wrap past Long.MAX_VALUE is covered too
    private final AtomicLong nanos =
            new AtomicLong(Long.MAX_VALUE - Duration.ofMinutes(10).toNanos());
    private final TokenIssuer issuer = new TokenIssuerImpl(nanos::get);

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

        advance(Duration.ofMinutes(31));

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

    @Test
    void aTokenIsValidUpToItsValidityOnTheMonotonicSourceAndNotAfter() {
        ReviewScope scope = createScope(1);
        BearerToken token = issuer.issue(scope, Duration.ofMinutes(30));

        // The source wraps past Long.MAX_VALUE on the way: only differences count
        advance(Duration.ofMinutes(30));
        assertTrue(issuer.validate(token).isPresent(), "valid at its last nanosecond");

        advance(Duration.ofNanos(1));
        assertFalse(issuer.validate(token).isPresent(), "expired one nanosecond later");
    }

    @Test
    void aValidityTooLongToCountInNanosecondsNeverExpires() {
        BearerToken token = issuer.issue(createScope(1), Duration.ofDays(365 * 1000L));

        advance(Duration.ofDays(365 * 200L));

        assertTrue(issuer.validate(token).isPresent());
    }

    private void advance(Duration by) {
        nanos.addAndGet(by.toNanos());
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
