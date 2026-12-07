package dev.joao.skeptic.ai.rundir;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * FIX-6 C1: the installed app reads the Claude settings schema from the classpath, not from {@code contracts/} next
 * to its working directory. The bundled copy must be the contract, byte for byte.
 */
class BundledSettingsSchemaTest {
    @TempDir
    Path temp;

    @Test
    void theBundledSchemaIsTheContract() throws IOException {
        byte[] contract = Files.readAllBytes(repoRoot().resolve("contracts/claude-settings.schema.json"));
        try (InputStream bundled = RunDirectories.settingsSchema()) {
            assertThat(bundled.readAllBytes()).isEqualTo(contract);
        }
    }

    @Test
    void aBuilderFromTheBundledSchemaBuildsAValidRunDirectory() throws IOException {
        var git = InMemoryGit.of(RepoSpec.builder()
                .commit("base", List.of(), Map.of("CLAUDE.md", "# Project\n"))
                .ref("master", "base")
                .build());
        CommitSha base = git.sha("base");
        RunDirectoryBuilder builder;
        try (InputStream schema = RunDirectories.settingsSchema();
                InputStream tools = Files.newInputStream(repoRoot().resolve("contracts/mcp-tools.json"))) {
            builder = RunDirectories.builder(schema, tools, "");
        }

        RunDirectoryResult result = builder.build(
                new RunSpec(
                        PrNumber.of(101),
                        base,
                        base,
                        temp.resolve("run"),
                        repoRoot().resolve("modules/ai/src/test/resources/rundir/fixture-skill"),
                        "http://127.0.0.1:7779/mcp",
                        "token",
                        Set.of("core"),
                        "Facts.",
                        "high"),
                git,
                new MutableClock(Instant.parse("2026-12-07T10:00:00Z")));

        assertThat(result).isInstanceOf(RunDirectoryResult.Valid.class);
    }

    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }
}
