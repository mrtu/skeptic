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
                .on(cmd("git", "cat-file", "-t"), ProcessResult.ok("tree\n"))
                .on(cmd("git", "ls-tree"), ProcessResult.ok("100644 blob " + oid() + "\tA.java\0"));
        RealGitObjects git = new RealGitObjects(runner, tempDir);

        assertThat(git.tree(SHA, RepoPath.of("src/main")))
                .hasValueSatisfying(entries -> assertThat(entries)
                        .containsExactly(new TreeEntry("A.java", RepoPath.of("src/main/A.java"), TreeEntry.Kind.FILE)));
        assertThat(git.tree(SHA)).isPresent();

        assertThat(runner.calls().get(0).command())
                .as("the path must name a tree first")
                .containsExactly("git", "cat-file", "-t", SHA.hex() + ":src/main");
        ProcessSpec dir = runner.calls().get(1);
        assertThat(dir.command()).containsExactly("git", "ls-tree", "-z", SHA.hex() + ":src/main");
        assertThat(dir.inheritEnvironment()).isFalse();
        assertThat(dir.environment()).containsEntry("GIT_CONFIG_GLOBAL", "/dev/null");
        assertThat(dir.maxOutputBytes()).isEqualTo(RealGitObjects.MAX_TREE_BYTES);
        assertThat(dir.timeout()).isPositive();
        assertThat(runner.calls().get(2).command()).containsExactly("git", "ls-tree", "-z", SHA.hex() + "^{tree}");
    }

    @Test
    void aFolderGitCannotListIsEmptyButCutOrLateOutputIsAFailure() {
        ScriptedProcessRunner refused = new ScriptedProcessRunner()
                .on(
                        cmd("git", "cat-file", "-t"),
                        new ProcessResult(
                                128,
                                new byte[0],
                                bytes("fatal: not a valid object name"),
                                Duration.ZERO,
                                false,
                                false));
        assertThat(new RealGitObjects(refused, tempDir).tree(SHA, RepoPath.of("x")))
                .isEmpty();

        // A tree git then cannot list is a broken clone, not a missing folder (wave UXa review, UX-3 smaller)
        ScriptedProcessRunner broken = new ScriptedProcessRunner()
                .on(cmd("git", "cat-file", "-t"), ProcessResult.ok("tree\n"))
                .on(
                        cmd("git", "ls-tree"),
                        new ProcessResult(
                                128, new byte[0], bytes("fatal: bad tree object"), Duration.ZERO, false, false));
        assertThatThrownBy(() -> new RealGitObjects(broken, tempDir).tree(SHA, RepoPath.of("x")))
                .isInstanceOf(InfrastructureException.class);

        String record = "100644 blob " + oid() + "\tA.java\0";
        ScriptedProcessRunner truncated = new ScriptedProcessRunner()
                .on(
                        cmd("git", "ls-tree"),
                        new ProcessResult(143, bytes(record), new byte[0], Duration.ZERO, false, true));
        assertThatThrownBy(() -> new RealGitObjects(truncated, tempDir).tree(SHA))
                .isInstanceOf(InfrastructureException.class);

        ScriptedProcessRunner late = new ScriptedProcessRunner()
                .on(cmd("git", "cat-file", "-t"), ProcessResult.ok("tree\n"))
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

    /**
     * Wave UXa review, UX3-5: {@code git ls-tree <sha>:<path>} peels a submodule entry whose commit is in the clone to
     * that commit's root, so {@code /tree?path=sub} listed another commit's files. A submodule is no folder.
     */
    @Test
    void aSubmoduleWhoseCommitIsInTheCloneIsNoFolder() throws Exception {
        Map<String, String> other = Map.of("secret/key.txt", "k\n", "notes.txt", "n\n");
        CommitSha target = RepoBuilder.at(tempDir.resolve("probe"))
                .build(RepoSpec.builder().commit("other", List.of(), other).build())
                .get("other");
        Path repo = tempDir.resolve("subs");
        Map<String, CommitSha> shas = RepoBuilder.at(repo)
                .build(RepoSpec.builder()
                        .commit("other", List.of(), other)
                        .commit(
                                "pr",
                                List.of("other"),
                                Map.of("README.md", "r\n", "sub", target.hex(), "dir/a.txt", "a\n"),
                                Map.of("sub", "160000"))
                        .build());
        assertThat(shas.get("other"))
                .as("the submodule names a commit the clone has")
                .isEqualTo(target);
        CommitSha pr = shas.get("pr");

        try (RealGitObjects git = new RealGitObjects(ProcessRunners.jdk(), repo)) {
            assertThat(names(git.tree(pr))).contains("sub", "dir");
            assertThat(git.tree(pr, RepoPath.of("sub"))).isEmpty();
            assertThat(git.tree(pr, RepoPath.of("sub/secret"))).isEmpty();
            assertThat(git.tree(pr, RepoPath.of("README.md")))
                    .as("a file is no folder")
                    .isEmpty();
            assertThat(names(git.tree(pr, RepoPath.of("dir")))).containsExactly("dir/a.txt");
        }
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
