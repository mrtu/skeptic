package dev.joao.skeptic.ai.rundir;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.internal.rundir.RunDirectoryBuilders;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The addendum names the nine navigation tools exactly when {@code skeptic.features.navigation} is on, which is when
 * the MCP server serves them (APP4-6), so the agent is never told of a tool {@code tools/list} lacks, nor left
 * unaware of one it has.
 */
class AddendumGeneratorNavigationTest {

    /** The tools {@code NavTools.NAV_TOOLS} registers. */
    static final List<String> NAVIGATION_TOOLS = List.of(
            "symbol",
            "definition",
            "callers",
            "callees",
            "overrides",
            "paths_to_entry_points",
            "call_graph_diff",
            "compile_errors",
            "tests_for");

    @TempDir
    Path tempDir;

    private static Path repoRoot() throws IOException {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IOException("Repository root not found (no settings.gradle.kts)");
    }

    private static InputStream contract(String name) throws IOException {
        return new FileInputStream(repoRoot().resolve("contracts").resolve(name).toFile());
    }

    private String addendum(Set<String> features) throws IOException {
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("base", List.of(), Map.of("README.md", "# Repo"))
                .build());
        RunSpec spec = new RunSpec(
                new PrNumber(7),
                git.sha("base"),
                git.sha("base"),
                tempDir.resolve(
                        "run-" + String.join("-", features.stream().sorted().toList())),
                repoRoot().resolve("modules/ai/src/test/resources/rundir/fixture-skill"),
                "http://127.0.0.1:7779/mcp",
                "token",
                features,
                "Facts.",
                "low");
        var builder = RunDirectoryBuilders.create(
                contract("claude-settings.schema.json"), contract("mcp-tools.json"), "British English.");
        var dir = ((RunDirectoryResult.Valid) builder.build(spec, git, new MutableClock())).directory();
        return Files.readString(dir.addendumFile());
    }

    @Test
    void withNavigationOnTheAddendumNamesEveryNavigationTool() throws IOException {
        String addendum = addendum(Set.of("core", "navigation"));

        for (String tool : NAVIGATION_TOOLS) {
            assertThat(addendum).as(tool).contains("`" + tool + "`");
        }
    }

    @Test
    void withNavigationOffTheAddendumNamesNone() throws IOException {
        String addendum = addendum(Set.of("core", "impact"));

        for (String tool : NAVIGATION_TOOLS) {
            assertThat(addendum).as(tool).doesNotContain("`" + tool + "`");
        }
    }
}
