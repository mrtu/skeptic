package dev.joao.skeptic.git.internal;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.TreeEntry;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RealGitObjects#tree}: one {@code git ls-tree} with an argument array, a clean environment and an output cap,
 * whose names are taken as they are and never as options or pathspecs (UX-3).
 */
class RealGitObjectsTreeTest {
    private static final CommitSha SHA = CommitSha.of("a".repeat(40));

    @TempDir
    Path tempDir;

    @Test
    void runsOneLsTreeOfTheCommitsOwnTreeWithBoundedOutput() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(cmd("git", "ls-tree"), ProcessResult.ok("100644 blob " + oid() + "\tA.java\0"));
        RealGitObjects git = new RealGitObjects(runner, tempDir);

        assertThat(git.tree(SHA, RepoPath.of("src/main")))
                .hasValueSatisfying(entries -> assertThat(entries)
                        .containsExactly(new TreeEntry("A.java", RepoPath.of("src/main/A.java"), TreeEntry.Kind.FILE)));
        assertThat(git.tree(SHA)).isPresent();

        ProcessSpec dir = runner.calls().get(0);
        assertThat(dir.command()).containsExactly("git", "ls-tree", "-z", SHA.hex() + ":src/main");
        assertThat(dir.inheritEnvironment()).isFalse();
        assertThat(dir.environment()).containsEntry("GIT_CONFIG_GLOBAL", "/dev/null");
        assertThat(dir.maxOutputBytes()).isEqualTo(RealGitObjects.MAX_TREE_BYTES);
        assertThat(dir.timeout()).isPositive();
        assertThat(runner.calls().get(1).command()).containsExactly("git", "ls-tree", "-z", SHA.hex() + "^{tree}");
    }

    @Test
    void aFolderGitCannotListIsEmptyButCutOrLateOutputIsAFailure() {
        ScriptedProcessRunner refused = new ScriptedProcessRunner()
                .on(
                        cmd("git", "ls-tree"),
                        new ProcessResult(
                                128, new byte[0], bytes("fatal: not a tree object"), Duration.ZERO, false, false));
        assertThat(new RealGitObjects(refused, tempDir).tree(SHA, RepoPath.of("x")))
                .isEmpty();

        String record = "100644 blob " + oid() + "\tA.java\0";
        ScriptedProcessRunner truncated = new ScriptedProcessRunner()
                .on(
                        cmd("git", "ls-tree"),
                        new ProcessResult(143, bytes(record), new byte[0], Duration.ZERO, false, true));
        assertThatThrownBy(() -> new RealGitObjects(truncated, tempDir).tree(SHA))
                .isInstanceOf(InfrastructureException.class);

        ScriptedProcessRunner late = new ScriptedProcessRunner()
                .on(
                        cmd("git", "ls-tree"),
                        new ProcessResult(143, bytes(record), new byte[0], Duration.ZERO, true, false));
        assertThatThrownBy(() -> new RealGitObjects(late, tempDir).tree(SHA, RepoPath.of("x")))
                .isInstanceOf(InfrastructureException.class);
    }

    @Test
    void recordsMapEveryModeAndRejectAnythingElse() {
        assertThat(RealGitObjects.parseTreeRecord("040000 tree " + oid() + "\tsrc", ""))
                .contains(new TreeEntry("src", RepoPath.of("src"), TreeEntry.Kind.DIR));
        assertThat(RealGitObjects.parseTreeRecord("100755 blob " + oid() + "\trun.sh", "bin/"))
                .contains(new TreeEntry("run.sh", RepoPath.of("bin/run.sh"), TreeEntry.Kind.FILE));
        assertThat(RealGitObjects.parseTreeRecord("120000 blob " + oid() + "\tlink", ""))
                .contains(new TreeEntry("link", RepoPath.of("link"), TreeEntry.Kind.LINK));
        assertThat(RealGitObjects.parseTreeRecord("160000 commit " + oid() + "\tlib", "vendor/"))
                .contains(new TreeEntry("lib", RepoPath.of("vendor/lib"), TreeEntry.Kind.SUBMODULE));
        assertThat(RealGitObjects.parseTreeRecord("100644 blob " + oid() + "\tname\twith tab", ""))
                .contains(new TreeEntry("name\twith tab", RepoPath.of("name\twith tab"), TreeEntry.Kind.FILE));
        assertThat(RealGitObjects.parseTreeRecord("100644 blob " + oid() + "\t..", ""))
                .as("a name git fsck refuses is left out")
                .isEmpty();
        for (String bad : List.of(
                "100644 blob " + oid() + " no-tab",
                "100644 blob\tshort",
                "100644 tag " + oid() + "\tx",
                "100644 blob " + oid() + "\t",
                "100644 blob " + oid() + "\ta/b")) {
            assertThatThrownBy(() -> RealGitObjects.parseTreeRecord(bad, ""))
                    .as(bad)
                    .isInstanceOf(InfrastructureException.class);
        }
    }

    @Test
    void namesThatLookLikeOptionsOrPathspecsAreListedAsTheyAre() throws Exception {
        Path repo = tempDir.resolve("repo");
        Map<String, CommitSha> shas = RepoBuilder.at(repo)
                .build(RepoSpec.builder()
                        .commit(
                                "c1",
                                List.of(),
                                Map.of(
                                        "-rf/x.txt", "x\n",
                                        ":(top)/y.txt", "y\n",
                                        "*/z.txt", "z\n",
                                        "a/.git-like/w.txt", "w\n"))
                        .build());
        RealGitObjects git = new RealGitObjects(ProcessRunners.jdk(), repo);
        CommitSha c1 = shas.get("c1");

        assertThat(names(git.tree(c1, RepoPath.of("-rf")))).containsExactly("-rf/x.txt");
        assertThat(names(git.tree(c1, RepoPath.of(":(top)")))).containsExactly(":(top)/y.txt");
        assertThat(names(git.tree(c1, RepoPath.of("*")))).containsExactly("*/z.txt");
        assertThat(names(git.tree(c1, RepoPath.of("a/.git-like")))).containsExactly("a/.git-like/w.txt");
        git.close();
    }

    private static List<String> names(Optional<List<TreeEntry>> entries) {
        return entries.orElseThrow().stream().map(e -> e.path().value()).toList();
    }

    private static String oid() {
        return "0123456789abcdef0123456789abcdef01234567";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
