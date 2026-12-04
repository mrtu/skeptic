package dev.joao.skeptic.git;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.git.internal.RepoBuilder;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link JobClone}. */
class JobCloneTest {
    @TempDir
    Path tempDir;

    private Path mainClonePath;
    private Path jobClonePath;
    private GitModule git;
    private ProcessRunner runner;
    private Map<String, CommitSha> shas;

    @BeforeEach
    void setUp() throws IOException, InterruptedException {
        runner = ProcessRunners.jdk();
        git = new GitModule(runner);

        // Create a main clone with a simple history
        mainClonePath = tempDir.resolve("main-clone");
        RepoSpec spec = RepoSpec.builder()
                .commit("root", List.of(), Map.of("README.md", "root\n"))
                .commit("m1", List.of("root"), Map.of("README.md", "master\n"))
                .commit("pr", List.of("root"), Map.of("README.md", "pr\n", ".claude/settings.json", "{}"))
                .ref("master", "m1")
                .ref("refs/pull/101/head", "pr")
                .build();

        shas = RepoBuilder.at(mainClonePath).build(spec);

        jobClonePath = tempDir.resolve("job-clone");
    }

    @Test
    void createsSharedCloneWithPinnedRefs() {
        JobClone jobClone = git.jobClone(jobClonePath, mainClonePath, "https://github.com/test/repo.git");
        jobClone.create(PrNumber.of(101), "master", shas.get("pr"), shas.get("m1"));

        // Check that the clone exists
        assertThat(jobClonePath.resolve(".git")).exists();

        // Check that it's a shared clone (has objects/info/alternates)
        assertThat(jobClonePath.resolve(".git/objects/info/alternates")).exists();

        // Check the refs
        List<String> refs = listRefs();
        assertThat(refs).contains("refs/review/101");
        assertThat(refs).contains("refs/remotes/origin/master");

        // Check the ref values
        assertThat(resolveRef("refs/review/101")).isEqualTo(shas.get("pr"));
        assertThat(resolveRef("refs/remotes/origin/master")).isEqualTo(shas.get("m1"));

        // Check that HEAD points to the pr commit
        assertThat(resolveRef("HEAD")).isEqualTo(shas.get("pr"));

        // Check that .claude/ was deleted
        assertThat(jobClonePath.resolve(".claude")).doesNotExist();
    }

    @Test
    void deletesAgentConfigFiles() throws IOException, InterruptedException {
        // Create a commit with .mcp.json as well
        Path tempRepo = tempDir.resolve("with-mcp");
        RepoSpec spec = RepoSpec.builder()
                .commit(
                        "root",
                        List.of(),
                        Map.of(
                                "README.md", "root\n",
                                ".claude/settings.json", "{}",
                                ".mcp.json", "{\"servers\":{}}"))
                .ref("refs/pull/102/head", "root")
                .build();

        Map<String, CommitSha> tempShas = RepoBuilder.at(tempRepo).build(spec);

        Path jobPath = tempDir.resolve("job-clone-2");
        JobClone jobClone = git.jobClone(jobPath, tempRepo, "https://github.com/test/repo.git");
        jobClone.create(PrNumber.of(102), "master", tempShas.get("root"), tempShas.get("root"));

        // Check that both were deleted
        assertThat(jobPath.resolve(".claude")).doesNotExist();
        assertThat(jobPath.resolve(".mcp.json")).doesNotExist();

        // But README.md should still exist
        assertThat(jobPath.resolve("README.md")).exists();
    }

    @Test
    void hooksAreDisabled() {
        JobClone jobClone = git.jobClone(jobClonePath, mainClonePath, "https://github.com/test/repo.git");
        jobClone.create(PrNumber.of(101), "master", shas.get("pr"), shas.get("m1"));

        String hooksPath = getGitConfig("core.hooksPath");
        assertThat(hooksPath).isEqualTo("/dev/null");
    }

    @Test
    void originUrlIsSet() {
        String githubUrl = "https://github.com/netspringio/netspring.git";
        JobClone jobClone = git.jobClone(jobClonePath, mainClonePath, githubUrl);
        jobClone.create(PrNumber.of(101), "master", shas.get("pr"), shas.get("m1"));

        String url = getGitConfig("remote.origin.url");
        assertThat(url).isEqualTo(githubUrl);
    }

    private List<String> listRefs() {
        ProcessResult result = runner.run(ProcessSpec.of("git", "for-each-ref", "--format=%(refname)")
                .in(jobClonePath)
                .timeout(Duration.ofSeconds(5))
                .build());
        return result.stdoutText().lines().filter(s -> !s.isBlank()).toList();
    }

    private CommitSha resolveRef(String ref) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "rev-parse", ref)
                .in(jobClonePath)
                .timeout(Duration.ofSeconds(5))
                .build());
        return CommitSha.of(result.stdoutText().strip());
    }

    private String getGitConfig(String key) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "config", key)
                .in(jobClonePath)
                .timeout(Duration.ofSeconds(5))
                .build());
        return result.stdoutText().strip();
    }
}
