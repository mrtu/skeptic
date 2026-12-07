package dev.joao.skeptic.git.internal.mapping;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.git.LineMapper.MappedRange;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.git.internal.RepoBuilder;
import dev.joao.skeptic.git.internal.diff.RealDiffSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link RealLineMapper} over real git for path edge cases, and over scripted git for failures and caching. */
class RealLineMapperTest {
    @TempDir
    Path tempDir;

    private static RepoPath p(String path) {
        return RepoPath.of(path);
    }

    private record Real(LineMapper lines, Map<String, CommitSha> shas) {
        CommitSha sha(String name) {
            return shas.get(name);
        }
    }

    private Real real(RepoSpec spec) throws IOException, InterruptedException {
        Path repo = tempDir.resolve("repo");
        Map<String, CommitSha> shas = RepoBuilder.at(repo).build(spec);
        return new Real(new GitModule(ProcessRunners.jdk()).lines(repo), shas);
    }

    @Test
    void anotherFilesNonAsciiPathDoesNotMakeEverythingUnmappable() throws Exception {
        Real r = real(RepoSpec.builder()
                .commit("base", List.of(), Map.of("plain.txt", "p1\np2\n", "café.txt", "c1\n"))
                .commit("head", List.of("base"), Map.of("plain.txt", "p1\np2\n", "café.txt", "c1 changed\n"))
                .build());

        assertThat(r.lines().map(p("plain.txt"), LineRange.of(1, 2), r.sha("base"), r.sha("head")))
                .contains(new MappedRange(p("plain.txt"), LineRange.of(1, 2)));
        assertThat(r.lines().map(p("café.txt"), LineRange.line(1), r.sha("base"), r.sha("head")))
                .isEmpty();
    }

    @Test
    void followsARenameBetweenNonAsciiNames() throws Exception {
        String body = "l1\nl2\nl3\nl4\nl5\n";
        Real r = real(RepoSpec.builder()
                .commit("base", List.of(), Map.of("café.txt", body))
                .commit("head", List.of("base"), Map.of("naïve.txt", "new top\n" + body))
                .build());

        assertThat(r.lines().map(p("café.txt"), LineRange.of(2, 3), r.sha("base"), r.sha("head")))
                .contains(new MappedRange(p("naïve.txt"), LineRange.of(3, 4)));
    }

    @Test
    void aChangeUnderABDirectoryIsSeen() throws Exception {
        Real r = real(RepoSpec.builder()
                .commit("base", List.of(), Map.of("x b/c.txt", "one\ntwo\n"))
                .commit("head", List.of("base"), Map.of("x b/c.txt", "one changed\ntwo\n"))
                .build());

        assertThat(r.lines().map(p("x b/c.txt"), LineRange.line(1), r.sha("base"), r.sha("head")))
                .isEmpty();
        assertThat(r.lines().map(p("x b/c.txt"), LineRange.line(2), r.sha("base"), r.sha("head")))
                .contains(new MappedRange(p("x b/c.txt"), LineRange.line(2)));
    }

    @Test
    void aChangedBinaryFileMapsNothing() throws Exception {
        Real r = real(RepoSpec.builder()
                .commit("base", List.of(), Map.of("img.bin", "a\nb\0\n"))
                .commit("head", List.of("base"), Map.of("img.bin", "a\nc\0\n"))
                .build());

        assertThat(r.lines().map(p("img.bin"), LineRange.line(1), r.sha("base"), r.sha("head")))
                .isEmpty();
    }

    // Scripted git: the blobs come from an in-memory repository, git diff from the script

    private static final RepoSpec SPEC = RepoSpec.builder()
            .commit("a", List.of(), Map.of("f.txt", "one\ntwo\n"))
            .commit("b", List.of("a"), Map.of("f.txt", "zero\none\ntwo\n"))
            .build();

    private final InMemoryGit memory = InMemoryGit.of(SPEC);
    private final CommitSha a = memory.sha("a");
    private final CommitSha b = memory.sha("b");

    private RealLineMapper scripted(ScriptedProcessRunner runner) {
        return new RealLineMapper(new RealDiffSource(runner, tempDir, memory), memory);
    }

    private static final Predicate<ProcessSpec> DIFF = cmd("git", "diff");
    private static final Predicate<ProcessSpec> EXISTS = cmd("git", "cat-file", "-e");

    private static final String INSERT_AT_TOP = """
            diff --git a/f.txt b/f.txt
            index 1111111111111111111111111111111111111111..2222222222222222222222222222222222222222 100644
            --- a/f.txt
            +++ b/f.txt
            @@ -0,0 +1 @@
            +zero
            """;

    @Test
    void theDiffForAPairIsComputedOnce() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(INSERT_AT_TOP));
        RealLineMapper mapper = scripted(runner);

        assertThat(mapper.map(p("f.txt"), LineRange.line(1), a, b))
                .contains(new MappedRange(p("f.txt"), LineRange.line(2)));
        assertThat(mapper.map(p("f.txt"), LineRange.line(2), a, b))
                .contains(new MappedRange(p("f.txt"), LineRange.line(3)));

        assertThat(runner.calls()).filteredOn(DIFF).hasSize(1);
    }

    @Test
    void theCacheIsPerPairAndBounded() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(INSERT_AT_TOP));
        RealLineMapper mapper = scripted(runner);

        mapper.map(p("f.txt"), LineRange.line(1), a, b);
        mapper.map(p("f.txt"), LineRange.line(1), a, a);
        assertThat(runner.calls()).filteredOn(DIFF).hasSize(2);

        // fill the cache with other pairs so the first one is evicted
        for (int i = 0; i < RealLineMapper.CACHED_DIFFS; i++) {
            mapper.map(p("f.txt"), LineRange.line(1), a, CommitSha.of(String.format("%040x", i + 1)));
        }
        int before = runner.calls().size();
        mapper.map(p("f.txt"), LineRange.line(1), a, b);
        assertThat(runner.calls()).hasSize(before + 1);
    }

    @Test
    void gitDiffIsCappedAt16MiBNotTheGeneralCap() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(INSERT_AT_TOP));
        scripted(runner).map(p("f.txt"), LineRange.line(1), a, b);
        assertThat(runner.calls())
                .filteredOn(DIFF)
                .singleElement()
                .satisfies(spec -> assertThat(spec.maxOutputBytes())
                        .isEqualTo(16L * 1024 * 1024)
                        .isLessThan(ProcessSpec.DEFAULT_MAX_OUTPUT_BYTES));
        assertThat(RealDiffSource.MAX_DIFF_BYTES).isEqualTo(16L * 1024 * 1024);
    }

    @Test
    void aDiffBiggerThanTheWholeCacheBudgetIsNotKept() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(INSERT_AT_TOP));
        long one = RealLineMapper.weight(new RealDiffSource(runner, tempDir, memory).between(a, b));
        int before = runner.calls().size();
        RealLineMapper mapper = new RealLineMapper(new RealDiffSource(runner, tempDir, memory), memory, one - 1);

        mapper.map(p("f.txt"), LineRange.line(1), a, b);
        mapper.map(p("f.txt"), LineRange.line(1), a, b);

        assertThat(runner.calls().subList(before, runner.calls().size()))
                .filteredOn(DIFF)
                .hasSize(2);
        assertThat(mapper.cachedBytes()).isZero();
    }

    @Test
    void theCacheEvictsByBytesBeforeItIsFullByCount() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(INSERT_AT_TOP));
        long one = RealLineMapper.weight(new RealDiffSource(runner, tempDir, memory).between(a, b));
        RealLineMapper mapper = new RealLineMapper(new RealDiffSource(runner, tempDir, memory), memory, 3 * one);

        mapper.map(p("f.txt"), LineRange.line(1), a, b);
        mapper.map(p("f.txt"), LineRange.line(1), a, b);
        assertThat(mapper.cachedBytes()).as("a diff within the budget is kept").isEqualTo(one);
        // three more pairs: four diffs do not fit three diffs' budget, so the eldest goes, well before 8 entries
        for (int i = 1; i <= 3; i++) {
            mapper.map(p("f.txt"), LineRange.line(1), a, CommitSha.of(String.format("%040x", i)));
        }
        assertThat(mapper.cachedBytes()).isEqualTo(3 * one);
        int before = runner.calls().size();
        mapper.map(p("f.txt"), LineRange.line(1), a, b);
        assertThat(runner.calls().subList(before, runner.calls().size()))
                .filteredOn(DIFF)
                .hasSize(1);
        assertThat(mapper.cachedBytes()).isLessThanOrEqualTo(3 * one);
    }

    @Test
    void theWeightGrowsWithTheTextOfTheDiff() {
        ScriptedProcessRunner small = new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(INSERT_AT_TOP));
        ScriptedProcessRunner big = new ScriptedProcessRunner()
                .on(DIFF, ProcessResult.ok(INSERT_AT_TOP.replace("+zero", "+" + "z".repeat(10_000))));
        long smallWeight = RealLineMapper.weight(new RealDiffSource(small, tempDir, memory).between(a, b));
        long bigWeight = RealLineMapper.weight(new RealDiffSource(big, tempDir, memory).between(a, b));
        assertThat(bigWeight - smallWeight).isGreaterThanOrEqualTo(2L * (10_000 - 4));
    }

    @Test
    void anUnknownTargetCommitMapsNothing() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(DIFF, ProcessResult.failed(128, "fatal: bad object"))
                .on(cmd("git", "cat-file", "-e", a.hex() + "^{commit}"), ProcessResult.ok(""))
                .on(EXISTS, ProcessResult.failed(128, "fatal: Not a valid object name"));

        assertThat(scripted(runner).map(p("f.txt"), LineRange.line(1), a, b)).isEmpty();
    }

    @Test
    void aFailingDiffBetweenKnownCommitsPropagates() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(DIFF, ProcessResult.failed(128, "fatal: out of memory"))
                .on(EXISTS, ProcessResult.ok(""));

        assertThatThrownBy(() -> scripted(runner).map(p("f.txt"), LineRange.line(1), a, b))
                .isInstanceOf(InfrastructureException.class)
                .hasMessageContaining("out of memory");
    }

    @Test
    void aTimeoutPropagates() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(DIFF, new ProcessResult(143, new byte[0], new byte[0], Duration.ofSeconds(30), true))
                .on(EXISTS, ProcessResult.ok(""));

        assertThatThrownBy(() -> scripted(runner).map(p("f.txt"), LineRange.line(1), a, b))
                .isInstanceOf(InfrastructureException.class)
                .hasMessageContaining("timed out");
    }

    @Test
    void outputOverTheCapPropagates() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        DIFF,
                        new ProcessResult(
                                0,
                                INSERT_AT_TOP.getBytes(StandardCharsets.UTF_8),
                                new byte[0],
                                Duration.ZERO,
                                false,
                                true))
                .on(EXISTS, ProcessResult.ok(""));

        assertThatThrownBy(() -> scripted(runner).map(p("f.txt"), LineRange.line(1), a, b))
                .isInstanceOf(InfrastructureException.class)
                .hasMessageContaining("cap");
    }

    @Test
    void aPathTheDiffCannotHoldPropagates() {
        String text = """
                diff --git a/../evil b/../evil
                --- a/../evil
                +++ b/../evil
                @@ -1 +1 @@
                -x
                +y
                """;
        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(text));

        assertThatThrownBy(() -> scripted(runner).map(p("f.txt"), LineRange.line(1), a, b))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bad path");
    }

    @Test
    void aMalformedDiffPropagates() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(INSERT_AT_TOP.replace("+zero\n", "")));

        assertThatThrownBy(() -> scripted(runner).map(p("f.txt"), LineRange.line(1), a, b))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aHunkWithAnEmptyBaseSideInsertsAfterItsStartLine() {
        // as git diff -U0 prints an insertion after line 1: line 1 stays, line 2 moves down
        String text = """
                diff --git a/f.txt b/f.txt
                --- a/f.txt
                +++ b/f.txt
                @@ -1,0 +2 @@
                +mid
                """;
        RealLineMapper mapper = scripted(new ScriptedProcessRunner().on(DIFF, ProcessResult.ok(text)));

        assertThat(mapper.map(p("f.txt"), LineRange.line(1), a, b))
                .contains(new MappedRange(p("f.txt"), LineRange.line(1)));
        assertThat(mapper.map(p("f.txt"), LineRange.of(1, 2), a, b)).isEmpty();
        assertThat(mapper.map(p("f.txt"), LineRange.line(2), a, b))
                .contains(new MappedRange(p("f.txt"), LineRange.line(3)));
    }
}
