package dev.joao.skeptic.mcp.ask;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryAskSink;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * An ask on one finding of PR 101, over a small repository, with the ask tools bound to its scope and an
 * {@link InMemoryAskSink}.
 *
 * <p>{@code src/Svc.java} changes line 3 from {@code int b} to {@code long b}. {@code bin/blob.bin} is binary and
 * {@code gen/Huge.txt} one byte over 2 MiB at both sides. {@code src/Secret.java} exists only at a commit outside the
 * scope, {@code elsewhere}.
 */
final class AskFixture {
    static final PrNumber PR = PrNumber.of(101);
    static final String SVC_BASE = "class Svc {\n  int a;\n  int b;\n  void run() {\n    a = b;\n  }\n}\n";
    static final String SVC_HEAD = "class Svc {\n  int a;\n  long b;\n  void run() {\n    a = b;\n  }\n}\n";
    static final String HUGE = "x".repeat(2 * 1024 * 1024 + 1);
    static final FindingKey FINDING = FindingKey.of("01JF5Q7A0000000000000F1ND1");
    static final FindingKey OTHER_FINDING = FindingKey.of("01JF5Q7A0000000000000F1ND2");

    final ObjectMapper mapper = new ObjectMapper();
    final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("src/Svc.java", SVC_BASE, "bin/blob.bin", "a\0b", "gen/Huge.txt", HUGE))
            .commit(
                    "head",
                    List.of("base"),
                    Map.of("src/Svc.java", SVC_HEAD, "bin/blob.bin", "a\0b", "gen/Huge.txt", HUGE))
            .commit("elsewhere", List.of("base"), Map.of("src/Secret.java", "class Secret {}\n"))
            .build());
    final InMemoryAskSink sink = new InMemoryAskSink(new UlidGenerator(new MutableClock(), new Random(7)));
    final AskScope scope = new AskScope(
            JobId.of("01JF5Q7A00000000000000J0B1"),
            PR,
            git.sha("base"),
            git.sha("head"),
            FINDING,
            "01JF5Q7A0000000000000MSG01");
    final AskScope otherScope = new AskScope(
            JobId.of("01JF5Q7A00000000000000J0B2"),
            PrNumber.of(18163),
            git.sha("base"),
            git.sha("elsewhere"),
            OTHER_FINDING,
            "01JF5Q7A0000000000000MSG02");

    /** When set, every diff fails as a git timeout would. */
    final AtomicBoolean diffFails = new AtomicBoolean();

    /** How many diffs were computed. */
    final List<String> diffs = new ArrayList<>();

    private final DiffSource diffSource = (base, head) -> {
        diffs.add(base.hex() + ".." + head.hex());
        if (diffFails.get()) {
            throw new dev.joao.skeptic.core.InfrastructureException("git diff timed out");
        }
        return git.diff(base, head);
    };

    final AskToolRegistry registry = registry(scope);

    AskToolRegistry registry(AskScope bound) {
        CodeFacts facts = new InMemoryCodeFacts();
        return AskTools.createRegistry(
                bound,
                sink,
                new AskTools.Sources(
                        new InMemoryPrSnapshots(),
                        new InMemoryFactsStore(),
                        git,
                        diffSource,
                        new StubCodeIntel(),
                        facts,
                        Optional.empty()),
                mapper,
                ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    ToolResult call(String tool, JsonNode args) {
        return registry.call(scope, tool, args);
    }

    ObjectNode anchor(String side, String path, int start, int end, String quoted) {
        return mapper.createObjectNode()
                .put("side", side)
                .put("path", path)
                .put("start", start)
                .put("end", end)
                .put("quoted", quoted);
    }

    ObjectNode evidence(ObjectNode... anchors) {
        ObjectNode args = mapper.createObjectNode().put("rationale", "Svc is the only caller of save.");
        var list = args.putArray("anchors");
        for (ObjectNode a : anchors) {
            list.add(a);
        }
        return args;
    }

    ObjectNode reanchor(ObjectNode anchor) {
        ObjectNode args = mapper.createObjectNode()
                .put("where", "`src/Svc.java:3` `long b`")
                .put("rationale", "The defect is the widening on line 3.");
        args.set("anchor", anchor);
        return args;
    }

    ObjectNode text(String field, String value) {
        ObjectNode args = mapper.createObjectNode().put("rationale", "The title should name the field.");
        args.putObject("fields").put(field, value);
        return args;
    }

    ObjectNode severity(String to) {
        return mapper.createObjectNode().put("to", to).put("rationale", "The filter guarantees the org.");
    }

    ObjectNode voiding() {
        return mapper.createObjectNode()
                .put("reason", "OrgFilter rejects requests without an org")
                .put("rationale", "OrgFilter.java:41 checks it first.");
    }

    ObjectNode reopen() {
        return mapper.createObjectNode().put("rationale", "The fix was reverted at head.");
    }

    ObjectNode reply(String text) {
        return mapper.createObjectNode().put("text", text);
    }

    static String status(ToolResult result) {
        return result.data().orElseThrow().path("status").asString();
    }

    static List<String> errors(ToolResult result) {
        List<String> out = new ArrayList<>();
        result.data().orElseThrow().path("errors").forEach(e -> out.add(e.asString()));
        return out;
    }

    /** The repository root, for the shared fake-claude scenarios. */
    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }

    /** A shared fake-claude scenario's {@code scenario.json}. */
    JsonNode scenario(String name) throws IOException {
        return mapper.readTree(Files.readString(repoRoot()
                .resolve("fixtures/fake-claude/scenarios")
                .resolve(name)
                .resolve("scenario.json")));
    }

    /** The MCP tool names a scenario's {@code system/init} lists, without the {@code mcp__skeptic__} prefix. */
    List<String> initTools(String scenario) throws IOException {
        Path trace = repoRoot()
                .resolve("fixtures/fake-claude/scenarios")
                .resolve(scenario)
                .resolve("trace.jsonl");
        JsonNode init = mapper.readTree(Files.readAllLines(trace).getFirst());
        List<String> out = new ArrayList<>();
        init.path("tools").forEach(t -> {
            if (t.asString().startsWith("mcp__skeptic__")) {
                out.add(t.asString().substring("mcp__skeptic__".length()));
            }
        });
        return out;
    }

    /** {@code PrDiff} of the scope, for tests that need the merge-base. */
    PrDiff prDiff() {
        return git.diff(scope.base(), scope.head());
    }

    CommitSha head() {
        return scope.head();
    }
}
