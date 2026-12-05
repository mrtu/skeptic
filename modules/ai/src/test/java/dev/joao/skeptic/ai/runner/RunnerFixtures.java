package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Run directories, fake-claude settings and runners for the runner and canary tests. */
public final class RunnerFixtures {
    public static final String MODEL = "claude-opus-5-5";
    public static final String SKILL_VERSION = "2026-09-09";
    public static final List<String> MCP_TOOLS = List.of("mcp__skeptic__plan", "mcp__skeptic__submit_finding");

    private RunnerFixtures() {}

    public static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }

    public static Path fakeClaude() {
        return repoRoot().resolve("fixtures/fake-claude/claude");
    }

    /** A shared fake-claude scenario. */
    public static Path scenario(String name) {
        return repoRoot().resolve("fixtures/fake-claude/scenarios").resolve(name);
    }

    /** A scenario only the runner tests use. */
    public static Path runnerScenario(String name) {
        return repoRoot()
                .resolve("modules/ai/src/test/resources/runner/scenarios")
                .resolve(name);
    }

    /** Builds a real run directory with AI-2's builder, the contracts and the fixture skill. */
    public static RunDirectory runDirectory(Path runRoot) throws IOException {
        Path root = repoRoot();
        var git = InMemoryGit.of(RepoSpec.builder()
                .commit("base", List.of(), Map.of("CLAUDE.md", "# Project\n"))
                .ref("master", "base")
                .build());
        var spec = new RunSpec(
                new PrNumber(101),
                git.sha("base"),
                git.sha("base"),
                runRoot,
                root.resolve("modules/ai/src/test/resources/rundir/fixture-skill"),
                "http://127.0.0.1:7779/mcp",
                "test-token",
                Set.of("core"),
                "Facts summary.",
                "high");
        try (InputStream schema = Files.newInputStream(root.resolve("contracts/claude-settings.schema.json"));
                InputStream tools = Files.newInputStream(root.resolve("contracts/mcp-tools.json"))) {
            var result = RunDirectories.builder(schema, tools, "")
                    .build(spec, git, new MutableClock(Instant.parse("2026-12-04T10:00:00Z")));
            if (result instanceof RunDirectoryResult.Valid valid) {
                return valid.directory();
            }
            throw new IllegalStateException("run directory invalid: " + result);
        }
    }

    /** Settings that launch fake-claude with {@code scenario}, logging its argv to {@code argsLog}. */
    public static ClaudeSettings fakeSettings(Path scenario, Path home, Path argsLog) {
        return new ClaudeSettings(
                fakeClaude(),
                home,
                "test-project",
                "global",
                Map.of("FAKE_CLAUDE_SCENARIO", scenario.toString(), "FAKE_CLAUDE_ARGS_LOG", argsLog.toString()));
    }

    public static RunnerOptions fastOptions() {
        return new RunnerOptions(
                Duration.ofSeconds(5),
                Duration.ofSeconds(5),
                Duration.ofMillis(250),
                Duration.ofMinutes(2),
                PriceTable.defaults());
    }

    public static ClaudeRunner runner(ClaudeSettings settings) {
        return new ClaudeRunner(
                ProcessRunners.jdk(),
                new MutableClock(Instant.parse("2026-12-04T10:00:00Z")),
                settings,
                Optional::empty,
                fastOptions());
    }

    public static StartupExpectations reviewExpectations() {
        return StartupExpectations.review(Optional.of(SKILL_VERSION), MCP_TOOLS);
    }
}
