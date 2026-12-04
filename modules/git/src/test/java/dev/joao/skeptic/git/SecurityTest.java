package dev.joao.skeptic.git;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.git.internal.RepoBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Security tests for hostile inputs (DESIGN §14). */
class SecurityTest {
    @TempDir
    Path tempDir;

    private GitObjects git;

    @BeforeEach
    void setUp() throws IOException, InterruptedException {
        Path repoPath = tempDir.resolve("repo");
        RepoSpec spec = RepoSpec.builder()
                .commit("root", List.of(), Map.of("file.txt", "content\n", "dash.txt", "a -x b\n"))
                .ref("master", "root")
                .build();

        RepoBuilder.at(repoPath).build(spec);

        GitModule module = new GitModule(ProcessRunners.jdk());
        git = module.objects(repoPath);
        this.repoPath = repoPath;
    }

    private Path repoPath;

    @Test
    void grepPatternIsNeverReadAsAnOption() {
        Path marker = tempDir.resolve("PWNED");
        CommitSha master = git.resolve("master").orElseThrow();

        List<GrepMatch> pager = git.grep(master, "--open-files-in-pager=touch " + marker, "*", 10);
        List<GrepMatch> dash = git.grep(master, "-x", "*", 10);

        assertThat(marker).doesNotExist();
        assertThat(pager).isEmpty();
        assertThat(dash).hasSize(1);
    }

    @Test
    void gitCallsUseACleanEnvironmentWithoutGitVariables() {
        ScriptedProcessRunner scripted = new ScriptedProcessRunner()
                .on(cmd("git"), ProcessResult.ok("0123456789012345678901234567890123456789\n"));

        new GitModule(scripted).objects(repoPath).resolve("master");

        ProcessSpec spec = scripted.calls().getFirst();
        assertThat(spec.inheritEnvironment()).isFalse();
        assertThat(spec.environment())
                .noneSatisfy((k, v) -> assertThat(k)
                        .startsWith("GIT_")
                        .isNotIn(
                                "GIT_CONFIG_GLOBAL",
                                "GIT_CONFIG_NOSYSTEM",
                                "GIT_TERMINAL_PROMPT",
                                "GIT_ALLOW_PROTOCOL"));
        assertThat(spec.environment()).containsEntry("GIT_CONFIG_GLOBAL", "/dev/null");
    }

    @Test
    void unsafeBaseBranchNamesAreRefused() {
        for (String bad : List.of(
                "-flag",
                "--upload-pack=x",
                "a..b",
                "main:refs/evil",
                "@{-1}",
                "a b",
                "x/",
                "/x",
                "a//b",
                "x.lock",
                "")) {
            assertThat(JobClone.isSafeBranchName(bad)).as(bad).isFalse();
        }
        for (String good : List.of("master", "feature/x-1", "release_1.2", "user/OA-123-fix")) {
            assertThat(JobClone.isSafeBranchName(good)).as(good).isTrue();
        }
        JobClone clone = new GitModule(ProcessRunners.jdk())
                .jobClone(tempDir.resolve("job"), repoPath, "https://github.com/o/r.git");
        CommitSha sha = git.resolve("master").orElseThrow();
        assertThatThrownBy(() -> clone.create(PrNumber.of(1), "-flag", sha, sha))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(tempDir.resolve("job")).doesNotExist();
    }

    @Test
    void agentConfigSymlinkIsRemovedWithoutTouchingItsTarget() throws Exception {
        Path outside = tempDir.resolve("outside");
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("keep.txt"), "keep\n");
        Path src = tempDir.resolve("linked");
        Files.createDirectories(src);
        git(src, "init", "-q");
        Files.writeString(src.resolve("README.md"), "x\n");
        Files.createSymbolicLink(src.resolve(".claude"), outside);
        Files.createSymbolicLink(src.resolve(".mcp.json"), outside.resolve("keep.txt"));
        git(src, "add", "-A");
        git(src, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "links");
        CommitSha head =
                new GitModule(ProcessRunners.jdk()).objects(src).resolve("HEAD").orElseThrow();

        Path job = tempDir.resolve("job-links");
        new GitModule(ProcessRunners.jdk())
                .jobClone(job, src, "https://github.com/o/r.git")
                .create(PrNumber.of(3), "master", head, head);

        assertThat(job.resolve(".claude")).doesNotExist();
        assertThat(Files.exists(job.resolve(".claude"), LinkOption.NOFOLLOW_LINKS))
                .isFalse();
        assertThat(Files.exists(job.resolve(".mcp.json"), LinkOption.NOFOLLOW_LINKS))
                .isFalse();
        assertThat(outside.resolve("keep.txt")).hasContent("keep");
    }

    private static void git(Path dir, String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", dir.toString()));
        cmd.addAll(List.of(args));
        ProcessResult r = ProcessRunners.jdk()
                .run(ProcessSpec.of(cmd).timeout(Duration.ofSeconds(30)).build());
        assertThat(r.exitCode()).as("%s: %s", cmd, r.stderrText()).isZero();
    }

    @Test
    void rejectsDashPrefixedRefs() {
        assertThatThrownBy(() -> git.resolve("--help"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("-");

        assertThatThrownBy(() -> git.resolve("-x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("-");
    }

    @Test
    void rejectsGlobsWithDotDot() {
        assertThatThrownBy(() -> git.files(git.resolve("master").orElseThrow(), "../etc/**"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("..");

        assertThatThrownBy(() -> git.files(git.resolve("master").orElseThrow(), "**/../../etc/*"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("..");
    }

    @Test
    void allowsValidGlobs() {
        // These should not throw
        assertThat(git.files(git.resolve("master").orElseThrow(), "**/*.txt")).isNotNull();
        assertThat(git.files(git.resolve("master").orElseThrow(), "*.txt")).isNotNull();
        assertThat(git.files(git.resolve("master").orElseThrow(), "src/**/*.java"))
                .isNotNull();
    }
}
