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
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link MainClone#fetch} against a local origin: master, the PR head and its stack parents, nothing else. */
class MainCloneTest {
    @TempDir
    Path temp;

    private final ProcessRunner runner = ProcessRunners.jdk();

    @Test
    void fetchPinsThePrHeadAndMasterAndFetchesTheStackParents() throws Exception {
        Path origin = temp.resolve("origin");
        Map<String, CommitSha> shas = RepoBuilder.at(origin)
                .build(RepoSpec.builder()
                        .commit("root", List.of(), Map.of("README.md", "root\n"))
                        .commit("m1", List.of("root"), Map.of("README.md", "master\n"))
                        .commit("parent", List.of("root"), Map.of("A.java", "a\n"))
                        .commit("pr", List.of("parent"), Map.of("A.java", "b\n"))
                        .ref("refs/heads/master", "m1")
                        .ref("refs/pull/6/head", "parent")
                        .ref("refs/pull/7/head", "pr")
                        .build());
        Path main = temp.resolve("clones/main");
        MainClone clone = new MainClone(runner, main, origin.toUri().toString());

        MainClone.FetchResult fetched = clone.fetch(PrNumber.of(7), List.of(PrNumber.of(6)));

        assertThat(fetched.head()).isEqualTo(shas.get("pr"));
        assertThat(fetched.baseTip()).isEqualTo(shas.get("m1"));
        assertThat(git(main, "rev-parse", "refs/pull/6/head"))
                .isEqualTo(shas.get("parent").hex());
        // A previous head is fetched on its own by the sync (PreviousHead), never by this fetch
        assertThat(git(main, "for-each-ref", "--format=%(refname)", "refs/heads/previous-7"))
                .isEmpty();
    }

    private String git(Path repo, String... args) {
        List<String> cmd = new java.util.ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        ProcessResult result = runner.run(
                ProcessSpec.of(cmd).in(repo).timeout(Duration.ofSeconds(30)).build());
        assertThat(result.succeeded()).as(result.stderrText()).isTrue();
        return result.stdoutText().strip();
    }
}
