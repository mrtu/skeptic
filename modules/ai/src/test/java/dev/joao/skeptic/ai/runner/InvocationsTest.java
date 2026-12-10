package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.core.model.PrNumber;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class InvocationsTest {
    private static final Path RUN = Path.of("/home/u/.skeptic/runs/01JRUN");
    private static final ClaudeSettings SETTINGS =
            ClaudeSettings.vertex(Path.of("/usr/local/bin/claude"), Path.of("/home/u"), "cmp-opal-dev-tbon", "global");

    static RunDirectory directory() {
        return new RunDirectory(
                RUN.resolve("repo"),
                RUN.resolve("work"),
                RUN.resolve("config"),
                RUN.resolve("control"),
                RUN.resolve("control/settings.json"),
                RUN.resolve("control/mcp.json"),
                RUN.resolve("control/addendum.md"),
                RUN.resolve("work/review"),
                "abc");
    }

    private static List<String> golden(String name) throws IOException {
        return Files.readAllLines(RunnerFixtures.repoRoot().resolve("modules/ai/src/test/resources/runner/" + name))
                .stream()
                .filter(l -> !l.startsWith("#") && !l.isEmpty())
                .toList();
    }

    @Test
    void argvMatchesDesignGolden() throws IOException {
        Invocation invocation = Invocations.review(
                SETTINGS, directory(), new PrNumber(18287), "claude-opus-5-5", "high", new BigDecimal("20.00"), 40123);

        assertThat(invocation.argv()).containsExactlyElementsOf(golden("argv-golden.txt"));
        assertThat(invocation.workingDirectory()).isEqualTo(RUN.resolve("repo"));
    }

    @Test
    void environmentMatchesDesignGolden() throws IOException {
        Invocation invocation = Invocations.review(
                SETTINGS, directory(), new PrNumber(18287), "claude-opus-5-5", "high", new BigDecimal("20"), 40123);

        List<String> env = invocation.environment().entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .sorted()
                .toList();
        assertThat(env).containsExactlyElementsOf(golden("env-golden.txt"));
    }

    @Test
    void resumeKeepsEveryFlagAndAddsResumeAfterThePrompt() {
        Invocation review = Invocations.review(
                SETTINGS, directory(), new PrNumber(18287), "claude-opus-5-5", "high", new BigDecimal("20"), 40123);
        Invocation resume = Invocations.build(
                SETTINGS,
                directory(),
                "Fix the lint errors",
                Optional.of("f109cc06-8f98-43ba-bd5a-7dc0dc00ce5d"),
                "claude-opus-5-5",
                "high",
                new BigDecimal("20"),
                40123);

        assertThat(resume.argv().subList(0, 5))
                .containsExactly(
                        "/usr/local/bin/claude",
                        "-p",
                        "Fix the lint errors",
                        "--resume",
                        "f109cc06-8f98-43ba-bd5a-7dc0dc00ce5d");
        assertThat(resume.argv().subList(5, resume.argv().size()))
                .containsExactlyElementsOf(
                        review.argv().subList(3, review.argv().size()));
        assertThat(resume.environment()).isEqualTo(review.environment());
    }

    @Test
    void budgetIsFormattedPlainly() {
        Invocation invocation =
                Invocations.review(SETTINGS, directory(), new PrNumber(1), "m", "high", new BigDecimal("7.50"), 1);
        assertThat(invocation.argv().getLast()).isEqualTo("7.5");
    }

    @Test
    void rejectsArgumentsThatCouldBecomeFlags() {
        assertThatThrownBy(() ->
                        Invocations.review(SETTINGS, directory(), new PrNumber(1), "--bare", "high", BigDecimal.ONE, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Invocations.build(
                        SETTINGS, directory(), "-x", Optional.empty(), "m", "high", BigDecimal.ONE, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Invocations.build(
                        SETTINGS, directory(), "p", Optional.of("--x"), "m", "high", BigDecimal.ONE, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        Invocations.review(SETTINGS, directory(), new PrNumber(1), "m", "high", BigDecimal.ZERO, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void extraEnvironmentCannotReplaceRunnerVariables() {
        assertThatThrownBy(() -> new ClaudeSettings(Path.of("/c"), Path.of("/h"), "p", "r", Map.of("PATH", "/evil")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClaudeSettings(Path.of("claude"), Path.of("/h"), "p", "r", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void runnerOptionsHaveNoCanarySettle() {
        // 2b A7: the settle time was never read, so it is gone from the API. JOB-2 added the stall timeout and the
        // sleep threshold, and kept the four-argument constructor with their defaults
        assertThat(java.util.Arrays.stream(RunnerOptions.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName))
                .containsExactly(
                        "terminateGrace",
                        "expansionTimeout",
                        "maxDuration",
                        "prices",
                        "stallTimeout",
                        "sleepThreshold");
        assertThat(RunnerOptions.class.getConstructors()).hasSize(2);
        assertThat(java.util.Arrays.stream(RunnerOptions.class.getMethods()).map(java.lang.reflect.Method::getName))
                .doesNotContain("canarySettle");
    }
}
