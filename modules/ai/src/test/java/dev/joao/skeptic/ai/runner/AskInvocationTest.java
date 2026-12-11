package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.ai.rundir.AskDirectory;
import dev.joao.skeptic.ai.stream.StartupAssertions;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The argv, environment and request of an ask (THR §2.2), against hand-written goldens. */
class AskInvocationTest {
    private static final Path RUN = Path.of("/home/u/.skeptic/runs/01JASK");
    private static final ClaudeSettings SETTINGS =
            ClaudeSettings.vertex(Path.of("/usr/local/bin/claude"), Path.of("/home/u"), "cmp-opal-dev-tbon", "global");
    private static final AskDirectory DIR = AskDirectory.under(RUN);
    private static final StartupExpectations EXPECT = StartupExpectations.ask(List.of("mcp__skeptic__thread_reply"));

    private static List<String> golden(String name) throws IOException {
        return Files.readAllLines(RunnerFixtures.repoRoot().resolve("modules/ai/src/test/resources/runner/" + name))
                .stream()
                .filter(l -> !l.startsWith("#") && !l.isEmpty())
                .toList();
    }

    private static Invocation ask() {
        return Invocations.ask(SETTINGS, DIR, "claude-opus-5-5", "medium", new BigDecimal("2.00"), 40123);
    }

    @Test
    void argvMatchesTheGolden() throws IOException {
        assertThat(ask().argv()).containsExactlyElementsOf(golden("ask-argv-golden.txt"));
    }

    @Test
    void environmentMatchesTheGolden() throws IOException {
        List<String> env = ask().environment().entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .sorted()
                .toList();
        assertThat(env).containsExactlyElementsOf(golden("ask-env-golden.txt"));
    }

    @Test
    void theAgentWorksInWorkWhichIsItsOnlyDirectory() {
        Invocation invocation = ask();

        assertThat(invocation.workingDirectory()).isEqualTo(RUN.resolve("work"));
        List<String> argv = invocation.argv();
        assertThat(argv.stream().filter("--add-dir"::equals)).hasSize(1);
        assertThat(argv.get(argv.indexOf("--add-dir") + 1))
                .isEqualTo(RUN.resolve("work").toString());
        assertThat(argv).noneMatch(a -> a.contains("/repo") || a.contains("/skills") || a.contains("control/bin"));
    }

    @Test
    void noRuleAllowsAShellAWriteOrASkill() {
        List<String> argv = ask().argv();
        List<String> allowed = argv.subList(argv.indexOf("--allowedTools") + 1, argv.indexOf("--add-dir"));

        assertThat(allowed).noneMatch(a -> a.startsWith("Bash") || a.startsWith("Edit") || a.startsWith("Write"));
        assertThat(allowed).noneMatch(a -> a.startsWith("Skill") || a.startsWith("NotebookEdit"));
        assertThat(allowed)
                .allMatch(a -> a.equals("mcp__skeptic")
                        || a.endsWith("(//" + RUN.toString().substring(1) + "/work/**)"));
        assertThat(argv.get(argv.indexOf("--tools") + 1)).isEqualTo("Read,Grep,Glob");
    }

    @Test
    void everyPathIsAbsolute() {
        Invocation invocation = ask();

        for (String arg : invocation.argv()) {
            if (arg.contains("/")) {
                assertThat(arg.startsWith("/") || arg.contains("(//") || arg.startsWith("Answer"))
                        .as(arg)
                        .isTrue();
            }
        }
        assertThat(invocation.environment().get("CLAUDE_CONFIG_DIR")).startsWith("/");
    }

    @Test
    void theAskToolsAreTheAssertionsTools() {
        assertThat(Set.copyOf(Invocations.ASK_TOOLS)).isEqualTo(StartupAssertions.Expected.ASK_BUILTIN_TOOLS);
    }

    @Test
    void aBadModelEffortOrBudgetIsRefused() {
        assertThatThrownBy(() -> Invocations.ask(SETTINGS, DIR, "--bare", "medium", BigDecimal.ONE, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Invocations.ask(SETTINGS, DIR, "m", "-x", BigDecimal.ONE, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Invocations.ask(SETTINGS, DIR, "m", "medium", BigDecimal.ZERO, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Invocations.ask(SETTINGS, DIR, "m", "medium", BigDecimal.ONE, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anAskRequestIsAFreshSessionWithTheFixedPromptAndNoSkill() {
        RunRequest request = RunRequest.ask(DIR, "claude-opus-5-5", "medium", new BigDecimal("2"), EXPECT);

        assertThat(request.isAsk()).isTrue();
        assertThat(request.prompt()).isEqualTo(Invocations.ASK_PROMPT);
        assertThat(request.resumeSession()).isEmpty();
        assertThat(request.checksExpansion()).isFalse();
        assertThat(request.priorSessionCostUsd()).isZero();
    }

    @Test
    void anAskRequestThatResumesOrLoadsASkillIsRefused() {
        BigDecimal two = new BigDecimal("2");
        assertThatThrownBy(() -> new RunRequest(DIR, "other prompt", Optional.empty(), "m", "medium", two, EXPECT, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new RunRequest(DIR, Invocations.ASK_PROMPT, Optional.of("s"), "m", "medium", two, EXPECT, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new RunRequest(DIR, Invocations.ASK_PROMPT, Optional.empty(), "m", "medium", two, EXPECT, 0.5))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RunRequest.ask(
                        DIR, "m", "medium", two, StartupExpectations.review(Optional.empty(), List.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RunRequest.ask(DIR, "m", "medium", two, StartupExpectations.none()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RunRequest.ask(
                        DIR,
                        "m",
                        "medium",
                        two,
                        new StartupExpectations(
                                Optional.empty(),
                                Optional.empty(),
                                Optional.of(
                                        new StartupExpectations.Mcp("skeptic", List.of("mcp__skeptic__x"), false)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RunRequest.ask(
                        DIR,
                        "m",
                        "medium",
                        two,
                        new StartupExpectations(
                                Optional.empty(),
                                Optional.of("2026-09-09"),
                                Optional.of(new StartupExpectations.Mcp("skeptic", List.of("mcp__skeptic__x"), true)))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theAskDirectoryKeepsControlOutsideWork() {
        assertThat(DIR.context()).isEqualTo(RUN.resolve("work/context"));
        assertThat(DIR.settingsFile().startsWith(DIR.work())).isFalse();
        assertThatThrownBy(() -> new AskDirectory(
                        RUN,
                        RUN.resolve("work"),
                        RUN.resolve("config"),
                        RUN.resolve("control"),
                        RUN.resolve("work/context"),
                        RUN.resolve("work/settings.json"),
                        RUN.resolve("control/mcp.json"),
                        RUN.resolve("control/addendum.md")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AskDirectory(
                        RUN,
                        RUN.resolve("work"),
                        Path.of("/elsewhere/config"),
                        RUN.resolve("control"),
                        RUN.resolve("work/context"),
                        RUN.resolve("control/settings.json"),
                        RUN.resolve("control/mcp.json"),
                        RUN.resolve("control/addendum.md")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AskDirectory.under(Path.of("relative/run")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
