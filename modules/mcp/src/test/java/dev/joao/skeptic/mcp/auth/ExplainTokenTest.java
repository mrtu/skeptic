package dev.joao.skeptic.mcp.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.internal.auth.TokenIssuerImpl;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * The third token kind (AI-9): an explain token resolves to its {@link ExplainScope} only, never to a review's or an
 * ask's, and neither of theirs resolves to an explanation's. Expiry is monotonic and revocation is per job.
 */
class ExplainTokenTest {
    private static final CommitSha BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");

    private final AtomicLong nanos =
            new AtomicLong(Long.MAX_VALUE - Duration.ofMinutes(10).toNanos());
    private final TokenIssuer issuer = new TokenIssuerImpl(nanos::get);

    static ExplainScope explain(int job) {
        return new ExplainScope(
                JobId.of("01JF5Q7A00000000000000J0B" + job),
                PrNumber.of(101),
                BASE,
                HEAD,
                Map.of("S1", Set.of("com.example.Svc#run()")));
    }

    @Test
    void anExplainTokenResolvesToItsScopeOnly() {
        ExplainScope scope = explain(1);
        BearerToken token = issuer.issueExplain(scope, Duration.ofMinutes(5));

        assertThat(issuer.validateExplain(token)).contains(scope);
        assertThat(issuer.resolve(token)).contains(new TokenScope.Explain(scope));
        assertThat(issuer.validate(token)).isEmpty();
        assertThat(issuer.validateAsk(token)).isEmpty();
    }

    @Test
    void reviewAndAskTokensNeverResolveToAnExplanation() {
        BearerToken review = issuer.issue(
                new ReviewScope(JobId.of("01JF5Q7A00000000000000J0B7"), PrNumber.of(101), BASE, HEAD, Set.of()),
                Duration.ofMinutes(5));
        BearerToken ask = issuer.issueAsk(
                new AskScope(
                        JobId.of("01JF5Q7A00000000000000J0B8"),
                        PrNumber.of(101),
                        BASE,
                        HEAD,
                        FindingKey.of("01JF5Q7A0000000000000F1ND1"),
                        "01JF5Q7A0000000000000MSG01"),
                Duration.ofMinutes(5));

        assertThat(issuer.validateExplain(review)).isEmpty();
        assertThat(issuer.validateExplain(ask)).isEmpty();
    }

    @Test
    void anExplainTokenExpiresOnTheMonotonicSource() {
        BearerToken token = issuer.issueExplain(explain(1), Duration.ofMinutes(5));

        nanos.addAndGet(Duration.ofMinutes(5).toNanos());
        assertThat(issuer.validateExplain(token)).isPresent();
        nanos.addAndGet(1);
        assertThat(issuer.validateExplain(token)).isEmpty();
    }

    @Test
    void revokingAnExplanationRevokesItsJobsTokensOnly() {
        ExplainScope first = explain(1);
        ExplainScope second = explain(2);
        BearerToken a = issuer.issueExplain(first, Duration.ofMinutes(5));
        BearerToken b = issuer.issueExplain(first, Duration.ofMinutes(5));
        BearerToken c = issuer.issueExplain(second, Duration.ofMinutes(5));
        BearerToken review = issuer.issue(
                new ReviewScope(first.job(), PrNumber.of(101), BASE, HEAD, Set.of()), Duration.ofMinutes(5));

        issuer.revokeExplain(first);

        // A replayed token of the ended job is refused
        assertThat(issuer.resolve(a)).isEmpty();
        assertThat(issuer.resolve(b)).isEmpty();
        assertThat(issuer.validateExplain(c)).contains(second);
        assertThat(issuer.validate(review)).isPresent();
    }

    @Test
    void anIssuerWrittenBeforeExplanationsIssuesNone() {
        TokenIssuer old = new TokenIssuer() {
            @Override
            public BearerToken issue(ReviewScope scope, Duration validity) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<ReviewScope> validate(BearerToken token) {
                return Optional.empty();
            }

            @Override
            public void revoke(BearerToken token) {}

            @Override
            public void revokeAll(ReviewScope scope) {}
        };

        assertThatThrownBy(() -> old.issueExplain(explain(1), Duration.ofMinutes(1)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(old.validateExplain(new BearerToken("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")))
                .isEmpty();
    }

    @Test
    void aStoryIdThatIsNotThePlansIsRefused() {
        assertThatThrownBy(() -> new ExplainScope(
                        JobId.of("01JF5Q7A00000000000000J0B1"),
                        PrNumber.of(101),
                        BASE,
                        HEAD,
                        Map.of("S1\n## x", Set.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
