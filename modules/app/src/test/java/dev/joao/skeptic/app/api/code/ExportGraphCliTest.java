package dev.joao.skeptic.app.api.code;

import static dev.joao.skeptic.app.api.code.CodeFixture.CODE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code bin/skeptic export-graph} against the real app on a random port over {@link CodeFixture}'s index: the file it
 * writes, and the errors it stops with, writing nothing.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, CodeFixture.Beans.class})
class ExportGraphCliTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Autowired
    dev.joao.skeptic.core.pr.PrSnapshots snapshots;

    Path home;

    @BeforeEach
    void setUp() throws IOException {
        snapshots.save(snapshot(7503, "head", Instant.parse("2026-12-01T10:00:00Z")));
        CODE.reset();
        home = Files.createTempDirectory("skeptic-export").toRealPath();
    }

    @AfterEach
    void tearDown() {
        CODE.reset();
    }

    @Test
    void writesTheGraphExportOfACommitUnderAScope() throws IOException {
        Path out = home.resolve("graph.json");

        ProcessResult result = skeptic("export-graph", sha("head").hex(), "src/main/java/a", out.toString());

        assertThat(result.exitCode())
                .as(result.stdoutText() + result.stderrText())
                .isZero();
        assertThat(result.stdoutText())
                .contains("Wrote " + out)
                .contains("graph export of " + sha("head").shortHex());
        JsonNode root = JSON.readTree(Files.readString(out));
        assertThat(root.get("format").asString()).isEqualTo("skeptic-graph");
        assertThat(root.get("commit").asString()).isEqualTo(sha("head").hex());
        assertThat(root.get("scope").asString()).isEqualTo("src/main/java/a");
        root.get("symbols").forEach(s -> assertThat(s.get("file").asString()).startsWith("src/main/java/a/"));
        assertThat(root.get("symbols")).isNotEmpty();
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void writesTheIdMapWithIds() throws IOException {
        Path out = home.resolve("ids.json");

        ProcessResult result = skeptic("export-graph", "--ids", sha("head").hex(), ".", out.toString());

        assertThat(result.exitCode())
                .as(result.stdoutText() + result.stderrText())
                .isZero();
        JsonNode root = JSON.readTree(Files.readString(out));
        assertThat(root.get("format").asString()).isEqualTo("skeptic-ids");
        assertThat(root.get("scope").asString()).isEmpty();
        List<String> files = new ArrayList<>();
        root.get("entries").forEach(e -> files.add(e.get("file").asString()));
        assertThat(files).contains(SERVICE);
    }

    @Test
    void aCommitTheAppDoesNotKnowWritesNothing() {
        Path out = home.resolve("graph.json");

        ProcessResult result = skeptic("export-graph", "e".repeat(40), ".", out.toString());

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderrText()).contains("Sync a PR whose head or base it is");
        assertThat(out).doesNotExist();
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void anIndexStillRunningPastTheTimeoutWritesNothing() {
        CODE.force(sha("head"), IndexStatus.State.INDEXING, 0.0, Map.of());
        Path out = home.resolve("graph.json");

        ProcessResult result =
                skeptic("export-graph", "--timeout", "1", sha("head").hex(), ".", out.toString());

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stdoutText())
                .contains("Waiting for the index of " + sha("head").shortHex());
        assertThat(result.stderrText()).contains("is still INDEXING");
        assertThat(out).doesNotExist();
    }

    @Test
    void aBadShaOrScopeIsAUsageError() {
        Path out = home.resolve("graph.json");

        assertThat(skeptic("export-graph", "abc", ".", out.toString()).exitCode())
                .isEqualTo(64);
        assertThat(skeptic("export-graph", sha("head").hex(), "../x", out.toString())
                        .exitCode())
                .isEqualTo(64);
        assertThat(skeptic("export-graph", sha("head").hex(), "/etc", out.toString())
                        .exitCode())
                .isEqualTo(64);
        assertThat(out).doesNotExist();
    }

    private List<Path> leftovers() {
        try (var files = Files.list(home)) {
            return files.filter(p -> p.getFileName().toString().startsWith(".skeptic-export-"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private ProcessResult skeptic(String... args) {
        List<String> command = new ArrayList<>();
        command.add(repo().resolve("bin/skeptic").toString());
        command.addAll(List.of(args));
        ProcessSpec spec = ProcessSpec.of(command)
                .in(home)
                .env(Map.of(
                        "PATH", System.getenv().getOrDefault("PATH", "/usr/bin:/bin"),
                        "HOME", home.toString(),
                        "LANG", "en_US.UTF-8",
                        "LC_ALL", "en_US.UTF-8",
                        "SKEPTIC_PORT", Integer.toString(port)))
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(60))
                .build();
        ProcessResult result = ProcessRunners.jdk().run(spec);
        assertThat(result.timedOut()).as("timed out: " + command).isFalse();
        return result;
    }

    private static Path repo() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("settings.gradle.kts"))
                    && Files.isRegularFile(dir.resolve("bin/skeptic"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }
}
