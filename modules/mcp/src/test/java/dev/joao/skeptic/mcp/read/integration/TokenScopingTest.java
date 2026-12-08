package dev.joao.skeptic.mcp.read.integration;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
