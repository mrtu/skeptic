package dev.joao.skeptic.mcp.read;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The snapshot and facts tools through the registry, on the {@code pr_context.sh} fixture: CI status case (wave 2a
 * review, MCP-1 M5), pinned head only (M6), {@code github_checks} fields and the {@code ci_log} flag (M7).
 */
class SnapshotToolsTest {
    private static final CommitSha A = CommitSha.of("a".repeat(40));
    private static final CommitSha B = CommitSha.of("b".repeat(40));
    private static final CommitSha MERGE_BASE = CommitSha.of("c".repeat(40));
    private static final PrNumber PR = PrNumber.of(101);

    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    private final InMemoryFactsStore facts = new InMemoryFactsStore();
    private final ToolRegistry registry =
            ReadTools.createRegistry(snapshots, facts, InMemoryGit.of(new RepoSpec(List.of(), Map.of())), mapper);

    private static ReviewScope pinnedAt(CommitSha head) {
        return new ReviewScope(JobId.of("01JDTEST00000000000000000A"), PR, MERGE_BASE, head, Set.of());
    }

    private JsonNode ok(ReviewScope scope, String tool, JsonNode args) {
        ToolResult result = registry.call(scope, tool, args);
        assertThat(result.error()).as(tool).isEmpty();
        return result.data().orElseThrow();
    }

    @Test
    void githubPrCountsUpperCaseStatusesFromPrContextScript() {
        snapshots.save(PrContextFixture.snapshot(A, MERGE_BASE));

        JsonNode ci = ok(pinnedAt(A), "github_pr", mapper.createObjectNode()).path("ci");

        assertThat(ci.path("passing").asInt()).isEqualTo(2);
        assertThat(ci.path("failing").asInt()).isEqualTo(3);
        assertThat(ci.path("pending").asInt()).isEqualTo(2);
    }

    @Test
    void githubPrCountsStatusesInAnyCase() {
        snapshots.save(snapshotWith(
                A,
                List.of(
                        check("a", "success"),
                        check("b", "Success"),
                        check("c", "failure"),
                        check("d", "cancelled"),
                        check("e", "pending"),
                        check("f", "in_progress"),
                        check("g", "skipped"))));

        JsonNode ci = ok(pinnedAt(A), "github_pr", mapper.createObjectNode()).path("ci");

        assertThat(ci.path("passing").asInt()).isEqualTo(2);
        assertThat(ci.path("failing").asInt()).isEqualTo(2);
        assertThat(ci.path("pending").asInt()).isEqualTo(2);
    }

    @Test
    void githubPrReportsTheStackParentFromTheFixture() {
        snapshots.save(PrContextFixture.snapshot(A, MERGE_BASE));

        assertThat(ok(pinnedAt(A), "github_pr", mapper.createObjectNode())
                        .path("stack")
                        .path("parent")
                        .asInt())
                .isEqualTo(100);
    }

    @Test
    void githubChecksSplitsStatusFromConclusion() {
        snapshots.save(PrContextFixture.snapshot(A, MERGE_BASE));

        List<String> rows = new ArrayList<>();
        ok(pinnedAt(A), "github_checks", mapper.createObjectNode())
                .path("checks")
                .forEach(c -> rows.add(
                        c.path("name").asString() + " " + c.path("status").asString() + " "
                                + c.path("conclusion").asString()));

        assertThat(rows)
                .containsExactly(
                        "build completed success",
                        "checkstyle completed neutral",
                        "codecov/patch pending ",
                        "deploy-preview expected ",
                        "integration completed failure",
                        "lint completed success",
                        "security completed timed_out",
                        "unit completed error");
    }

    @Test
    void githubThreadsOmitsPathAndLineOfAPrLevelThread() {
        snapshots.save(PrContextFixture.snapshot(A, MERGE_BASE));

        JsonNode threads =
                ok(pinnedAt(A), "github_threads", mapper.createObjectNode()).path("threads");

        assertThat(threads).hasSize(2);
        assertThat(threads.get(0).path("path").asString()).isEqualTo("src/main/java/demo/WidgetCache.java");
        assertThat(threads.get(0).path("line").asInt()).isEqualTo(12);
        assertThat(threads.get(1).has("path")).isFalse();
        assertThat(threads.get(1).has("line")).isFalse();
        assertThat(threads.get(1).path("resolved").asBoolean()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"github_pr", "github_threads", "github_checks", "ci_log"})
    void snapshotToolsRefuseAnotherHeadOfThePr(String tool) {
        // Only head B of the PR has a snapshot. The review is pinned to head A
        snapshots.save(PrContextFixture.snapshot(B, MERGE_BASE));
        JsonNode args =
                tool.equals("ci_log") ? mapper.createObjectNode().put("check", "build") : mapper.createObjectNode();

        ToolResult result = registry.call(pinnedAt(A), tool, args);

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("not_found");
            assertThat(e.message()).contains(A.hex()).doesNotContain(B.hex());
        });
    }

    @Test
    void snapshotToolsServeThePinnedHeadWhenSeveralExist() {
        snapshots.save(snapshotWith(A, List.of(check("only-at-a", "SUCCESS"))));
        snapshots.save(snapshotWith(B, List.of(check("only-at-b", "SUCCESS"))));

        JsonNode checks =
                ok(pinnedAt(A), "github_checks", mapper.createObjectNode()).path("checks");

        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).path("name").asString()).isEqualTo("only-at-a");
    }

    @Test
    void factsRefuseAnotherHeadOfThePr() {
        facts.save(new FactsPack(
                PR,
                B,
                MERGE_BASE,
                PrContextFixture.SYNCED,
                List.of(new Fact("F1", FactKind.SIZE, FactSource.GIT, B, "size at B", "{}"))));

        ToolResult result = registry.call(pinnedAt(A), "facts", mapper.createObjectNode());

        assertThat(result.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("not_found"));
    }

    @Test
    void ciLogTruncatedIsNotSetByTheLogText() {
        snapshots.save(snapshotWith(
                A, List.of(new CiCheck("build", "FAILURE", List.of("job"), List.of("error at x", "[truncated]")))));

        JsonNode out = ok(pinnedAt(A), "ci_log", mapper.createObjectNode().put("check", "build"));

        assertThat(out.path("truncated").asBoolean()).isFalse();
        assertThat(out.path("excerpt").asString()).isEqualTo("error at x\n[truncated]");
    }

    @Test
    void ciLogTruncatedIsSetWhenTheExcerptIsTrimmed() {
        List<String> log = new ArrayList<>();
        for (int i = 0; i < 5000; i++) {
            log.add("line " + i + " " + "x".repeat(40));
        }
        snapshots.save(snapshotWith(A, List.of(new CiCheck("build", "FAILURE", List.of("job"), log))));

        JsonNode out = ok(pinnedAt(A), "ci_log", mapper.createObjectNode().put("check", "build"));

        assertThat(out.path("truncated").asBoolean()).isTrue();
        assertThat(out.path("excerpt").asString()).startsWith("line 0 ").contains("more lines]");
        assertThat(mapper.writeValueAsBytes(out).length).isLessThanOrEqualTo(ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    private static CiCheck check(String name, String status) {
        return new CiCheck(name, status, List.of(), List.of());
    }

    private static PrSnapshot snapshotWith(CommitSha head, List<CiCheck> checks) {
        PrContext ctx = new PrContext(
                PR, "t", "alice", "", "OPEN", "master", MERGE_BASE, List.of(), List.of(), checks, List.of());
        return new PrSnapshot(
                PR,
                "t",
                "alice",
                "https://example.test/pull/101",
                "master",
                head,
                MERGE_BASE,
                MERGE_BASE,
                PrContextFixture.SYNCED,
                ctx);
    }
}
