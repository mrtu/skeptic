package dev.joao.skeptic.mcp.read.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryAskSink;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryProposals;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import dev.joao.skeptic.mcp.ask.AskToolRegistry;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.mcp.auth.TokenScope;
import dev.joao.skeptic.mcp.nav.NavTools;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import dev.joao.skeptic.mcp.submit.SubmitTools;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * End to end through token validation and the registry: a token only ever yields its own scope, and tools read the
 * PR and commits from the scope, never from arguments.
 */
final class TokenScopingTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final MutableClock clock = new MutableClock();
    private final java.util.concurrent.atomic.AtomicLong nanos = new java.util.concurrent.atomic.AtomicLong();
    private final TokenIssuer issuer = TokenIssuers.inMemory(nanos::get);
    private final InMemoryGit git = InMemoryGit.of(new RepoSpec(
            List.of(
                    new RepoSpec.CommitSpec("a", List.of(), Map.of("only-in-a.txt", "secret of A\n"), Map.of()),
                    new RepoSpec.CommitSpec("b", List.of(), Map.of("only-in-b.txt", "secret of B\n"), Map.of())),
            Map.of()));
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    private final ToolRegistry registry;
    private final ReviewScope scopeA = scope("01JDTEST00000000000000000A", 1, git.sha("a"));
    private final ReviewScope scopeB = scope("01JDTEST00000000000000000B", 2, git.sha("b"));

    TokenScopingTest() {
        save(1, "Title of A", git.sha("a"));
        save(2, "Title of B", git.sha("b"));
        registry = ReadTools.createRegistry(snapshots, new InMemoryFactsStore(), git, mapper);
    }

    @Test
    void aTokenYieldsOnlyItsOwnScopeAndToolsReadOnlyThatPr() {
        BearerToken tokenA = issuer.issue(scopeA, Duration.ofHours(1));
        issuer.issue(scopeB, Duration.ofHours(1));

        ReviewScope resolved = issuer.validate(tokenA).orElseThrow();
        assertThat(resolved).isEqualTo(scopeA);

        ToolResult pr = registry.call(resolved, "github_pr", mapper.createObjectNode());
        assertThat(pr.data().orElseThrow().get("number").asInt()).isEqualTo(1);
        assertThat(pr.toString()).doesNotContain("Title of B");
    }

    @Test
    void argumentsCannotNameAnotherPrOrCommit() {
        ReviewScope resolved =
                issuer.validate(issuer.issue(scopeA, Duration.ofHours(1))).orElseThrow();

        ObjectNode otherPr = mapper.createObjectNode().put("number", 2);
        assertThat(registry.call(resolved, "github_pr", otherPr).isSuccess()).isFalse();

        ObjectNode otherCommit =
                source("only-in-b.txt").put("commit", git.sha("b").hex());
        assertThat(registry.call(resolved, "source", otherCommit).isSuccess()).isFalse();

        ToolResult fileOfB = registry.call(resolved, "source", source("only-in-b.txt"));
        assertThat(fileOfB.isSuccess()).isFalse();
        assertThat(fileOfB.toString()).doesNotContain("secret of B");

        ToolResult fileOfA = registry.call(resolved, "source", source("only-in-a.txt"));
        assertThat(fileOfA.toString()).contains("secret of A");
    }

    @Test
    void expiredRevokedAndForgedTokensAreRefused() {
        BearerToken expiring = issuer.issue(scopeA, Duration.ofMinutes(5));
        BearerToken revoked = issuer.issue(scopeA, Duration.ofHours(1));
        BearerToken jobEnd = issuer.issue(scopeB, Duration.ofHours(1));

        issuer.revoke(revoked);
        issuer.revokeAll(scopeB);
        nanos.addAndGet(Duration.ofMinutes(5).plusSeconds(1).toNanos());

        assertThat(issuer.validate(expiring)).isEmpty();
        assertThat(issuer.validate(revoked)).isEmpty();
        assertThat(issuer.validate(jobEnd)).isEmpty();
        String forged = flipLastChar(issuer.issue(scopeA, Duration.ofHours(1)).value());
        assertThat(issuer.validate(new BearerToken(forged))).isEmpty();
    }

    @Test
    void theTokenValueNeverAppearsInResultsOrStrings() {
        BearerToken token = issuer.issue(scopeA, Duration.ofHours(1));
        ReviewScope resolved = issuer.validate(token).orElseThrow();

        assertThat(token.toString()).doesNotContain(token.value());
        assertThat(resolved.toString()).doesNotContain(token.value());
        for (String tool : Set.of("github_pr", "github_threads", "github_checks", "facts")) {
            assertThat(registry.call(resolved, tool, mapper.createObjectNode()).toString())
                    .doesNotContain(token.value());
        }
    }

    // --- Ask tokens (THR-3): a token resolves to a ReviewScope or an AskScope, never both ---

    private final AskScope askA = new AskScope(
            JobId.of("01JF5Q7A00000000000000J0B1"),
            PrNumber.of(1),
            git.sha("a"),
            git.sha("a"),
            FindingKey.of("01JF5Q7A0000000000000F1ND1"),
            "01JF5Q7A0000000000000MSG01");
    private final AskScope askB = new AskScope(
            JobId.of("01JF5Q7A00000000000000J0B2"),
            PrNumber.of(2),
            git.sha("b"),
            git.sha("b"),
            FindingKey.of("01JF5Q7A0000000000000F1ND2"),
            "01JF5Q7A0000000000000MSG02");
    private final InMemoryAskSink askSink = new InMemoryAskSink(new UlidGenerator(clock, new Random(3)));

    private AskToolRegistry askRegistry(AskScope scope) {
        return AskTools.createRegistry(
                scope,
                askSink,
                new AskTools.Sources(
                        snapshots,
                        new InMemoryFactsStore(),
                        git,
                        git,
                        new StubCodeIntel(),
                        new InMemoryCodeFacts(),
                        Optional.empty()),
                mapper,
                ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    /** What a review token is served: the read, navigation, submission and overlay tools. */
    private ToolRegistry reviewRegistry() {
        ToolRegistry review = ReadTools.createRegistry(snapshots, new InMemoryFactsStore(), git, mapper);
        NavTools.register(review, new StubCodeIntel(), new InMemoryCodeFacts(), git, Optional.empty(), mapper, true);
        SubmitTools.register(
                review,
                new InMemoryFindings(git, git, new UlidGenerator(clock, new Random(4))),
                new InMemoryProposals(Set.of("polymon")),
                git,
                git,
                mapper,
                true);
        return review;
    }

    @Test
    void anAskTokenResolvesToItsAskScopeOnly() {
        BearerToken ask = issuer.issueAsk(askA, Duration.ofMinutes(5));

        assertThat(issuer.validate(ask)).as("never a review scope").isEmpty();
        assertThat(issuer.validateAsk(ask)).contains(askA);
        assertThat(issuer.resolve(ask)).contains(new TokenScope.Ask(askA));
    }

    @Test
    void aReviewTokenResolvesToItsReviewScopeOnly() {
        BearerToken review = issuer.issue(scopeA, Duration.ofMinutes(5));

        assertThat(issuer.validateAsk(review)).as("never an ask scope").isEmpty();
        assertThat(issuer.resolve(review)).contains(new TokenScope.Review(scopeA));
    }

    @Test
    void anAskTokenCannotCallSubmitFindingOrAnyOverlayTool() {
        AskScope resolved =
                issuer.validateAsk(issuer.issueAsk(askA, Duration.ofMinutes(5))).orElseThrow();
        AskToolRegistry tools = askRegistry(resolved);

        for (String tool : Stream.concat(
                        Stream.of("submit_finding", "submit_disposition", "submit_hint", "plan", "unit", "overlay"),
                        SubmitTools.OVERLAY_TOOLS.stream())
                .toList()) {
            ToolResult result = tools.call(resolved, tool, mapper.createObjectNode());
            assertThat(result.error().orElseThrow().code()).as(tool).isEqualTo("tool_not_found");
        }
    }

    @Test
    void aReviewTokenCannotCallThreadReplyOrAnyProposeTool() {
        ReviewScope resolved =
                issuer.validate(issuer.issue(scopeA, Duration.ofMinutes(5))).orElseThrow();
        ToolRegistry review = reviewRegistry();

        assertThat(review.listTools()).contains("submit_finding", "overlay_flag", "plan");
        for (String tool : AskTools.ASK_ONLY_TOOLS) {
            ObjectNode args = mapper.createObjectNode().put("text", "hello").put("rationale", "r");
            ToolResult result = review.call(resolved, tool, args);
            assertThat(result.error().orElseThrow().code()).as(tool).isEqualTo("tool_not_found");
        }
        assertThat(askSink.reply(scopeA.job())).isEmpty();
    }

    @Test
    void anAskTokenOfAnotherFindingIsRefusedByThisAsksRegistry() {
        AskScope other =
                issuer.validateAsk(issuer.issueAsk(askB, Duration.ofMinutes(5))).orElseThrow();

        ToolResult result = askRegistry(askA)
                .call(other, "thread_reply", mapper.createObjectNode().put("text", "x"));

        assertThat(result.error().orElseThrow().code()).isEqualTo("forbidden");
        assertThat(askSink.reply(askA.job())).isEmpty();
        assertThat(askSink.reply(askB.job())).isEmpty();
    }

    @Test
    void askToolsReadOnlyTheAsksPr() {
        AskScope resolved =
                issuer.validateAsk(issuer.issueAsk(askA, Duration.ofMinutes(5))).orElseThrow();
        AskToolRegistry tools = askRegistry(resolved);

        ToolResult pr = tools.call(resolved, "github_pr", mapper.createObjectNode());
        assertThat(pr.data().orElseThrow().get("number").asInt()).isEqualTo(1);
        assertThat(tools.call(resolved, "source", source("only-in-b.txt")).toString())
                .doesNotContain("secret of B");
        assertThat(tools.call(resolved, "github_pr", mapper.createObjectNode().put("number", 2))
                        .isSuccess())
                .isFalse();
    }

    @Test
    void askTokensExpireAndAreRevokedWithTheirJobOnly() {
        BearerToken expiring = issuer.issueAsk(askA, Duration.ofMinutes(5));
        BearerToken jobEnd = issuer.issueAsk(askB, Duration.ofHours(1));
        BearerToken reviewOfSameJob = issuer.issue(
                new ReviewScope(askB.job(), askB.pr(), askB.base(), askB.head(), Set.of()), Duration.ofHours(1));
        BearerToken review = issuer.issue(scopeB, Duration.ofHours(1));

        issuer.revokeAsk(askB);
        issuer.revokeAll(scopeA);
        nanos.addAndGet(Duration.ofMinutes(5).plusSeconds(1).toNanos());

        assertThat(issuer.resolve(expiring)).isEmpty();
        assertThat(issuer.resolve(jobEnd)).isEmpty();
        assertThat(issuer.validate(reviewOfSameJob))
                .as("revokeAsk leaves review tokens")
                .isPresent();
        assertThat(issuer.validate(review)).isPresent();
    }

    @Test
    void revokingAReviewJobLeavesAskTokens() {
        BearerToken ask = issuer.issueAsk(askA, Duration.ofHours(1));

        issuer.revokeAll(new ReviewScope(askA.job(), askA.pr(), askA.base(), askA.head(), Set.of()));

        assertThat(issuer.validateAsk(ask)).contains(askA);
        issuer.revoke(ask);
        assertThat(issuer.resolve(ask)).isEmpty();
    }

    @Test
    void anIssuerWithoutAskSupportRefusesToIssueAndKnowsNoAskToken() {
        TokenIssuer reviewOnly = new TokenIssuer() {
            @Override
            public BearerToken issue(ReviewScope scope, Duration validity) {
                return issuer.issue(scope, validity);
            }

            @Override
            public Optional<ReviewScope> validate(BearerToken token) {
                return issuer.validate(token);
            }

            @Override
            public void revoke(BearerToken token) {}

            @Override
            public void revokeAll(ReviewScope scope) {}
        };
        BearerToken ask = issuer.issueAsk(askA, Duration.ofHours(1));

        assertThatThrownBy(() -> reviewOnly.issueAsk(askA, Duration.ofHours(1)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> reviewOnly.revokeAsk(askA)).isInstanceOf(UnsupportedOperationException.class);
        assertThat(reviewOnly.validateAsk(ask)).isEmpty();
        assertThat(reviewOnly.resolve(ask)).isEmpty();
        BearerToken review = reviewOnly.issue(scopeA, Duration.ofHours(1));
        assertThat(reviewOnly.resolve(review)).contains(new TokenScope.Review(scopeA));
    }

    private ObjectNode source(String path) {
        return mapper.createObjectNode().put("path", path).put("side", "HEAD");
    }

    private void save(int number, String title, CommitSha head) {
        PrContext ctx = new PrContext(
                PrNumber.of(number),
                title,
                "alice",
                "body",
                "open",
                "main",
                head,
                List.of(),
                List.of(),
                List.of(),
                List.of());
        snapshots.save(new PrSnapshot(
                PrNumber.of(number),
                title,
                "alice",
                "https://github.com/o/r/pull/" + number,
                "main",
                head,
                head,
                head,
                clock.instant(),
                ctx));
    }

    private static ReviewScope scope(String job, int pr, CommitSha sha) {
        return new ReviewScope(JobId.of(job), PrNumber.of(pr), sha, sha, Set.of());
    }

    private static String flipLastChar(String value) {
        char last = value.charAt(value.length() - 1);
        return value.substring(0, value.length() - 1) + (last == 'A' ? 'B' : 'A');
    }
}
