package dev.joao.skeptic.workflows.internal.trace;

import static dev.joao.skeptic.workflows.internal.trace.Streams.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.workflows.internal.trace.TraceStep.Kind;
import dev.joao.skeptic.workflows.internal.trace.TraceStep.Outcome;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** One step per stream event, the target each tool gets, outcomes, usage and hostile input (UX-4). */
class TraceStepsTest {

    private final TraceSteps steps = new TraceSteps(TracePrices.bundled());

    private List<TraceSteps.Emitted> run(String... lines) {
        List<TraceSteps.Emitted> emitted = new ArrayList<>();
        for (StreamEvent event : Streams.parse(List.of(lines))) {
            emitted.addAll(steps.on(event));
        }
        return emitted;
    }

    private List<TraceStep> tools(String... lines) {
        return run(lines).stream()
                .map(TraceSteps.Emitted::step)
                .filter(s -> s.kind() == Kind.TOOL || s.kind() == Kind.SUBMISSION)
                .filter(s -> s.outcome().isEmpty())
                .toList();
    }

    private TraceStep tool(String name, Map<String, Object> input) {
        List<TraceStep> found =
                tools(Streams.init(RUN, "claude-haiku-5-5"), Streams.toolUse("m1", "toolu_1", name, input));
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private static Optional<String> target(TraceStep step) {
        return step.target();
    }

    @Test
    void fileToolsShowThePathRelativeToTheRepositoryOrWork() {
        assertThat(target(tool("Read", Map.of("file_path", RUN + "/src/Main.java"))))
                .contains("src/Main.java");
        assertThat(target(tool("Edit", Map.of("file_path", "/runs/01JOB/work/review.md", "old_string", "secret"))))
                .contains("(work) review.md");
        assertThat(target(tool("Write", Map.of("file_path", "docs/a.md", "content", "x".repeat(10_000)))))
                .contains("docs/a.md");
        assertThat(target(tool("Read", Map.of("file_path", "/Users/someone/.ssh/id_rsa"))))
                .contains("(outside the run)");
        assertThat(target(tool("Read", Map.of("file_path", "/runs/01JOB/control/settings.json"))))
                .contains("(outside the run)");
        assertThat(target(tool("Read", Map.of("file_path", RUN)))).contains(".");
    }

    @Test
    void aPathWithDotDotIsResolvedAndOutsideTheRunIsNotShown() {
        assertThat(target(tool("Read", Map.of("file_path", RUN + "/../../../etc/passwd"))))
                .contains("(outside the run)");
        assertThat(target(tool("Read", Map.of("file_path", "../../etc/passwd"))))
                .contains("(outside the run)");
        assertThat(target(tool("Read", Map.of("file_path", RUN + "/src/../../work/previous.md"))))
                .contains("(work) previous.md");
        assertThat(target(tool("Read", Map.of("file_path", RUN + "/a/./b/../c.txt"))))
                .contains("a/c.txt");
        // A sibling whose name starts like the repository's is outside it
        assertThat(target(tool("Read", Map.of("file_path", "/runs/01JOB/repository/x"))))
                .contains("(outside the run)");
    }

    @Test
    void beforeInitRelativePathsShowAndAbsoluteOnesAreOutside() {
        List<TraceStep> found = tools(
                Streams.toolUse("m1", "t1", "Read", Map.of("file_path", "src/A.java")),
                Streams.toolUse("m1", "t2", "Read", Map.of("file_path", "/runs/01JOB/repo/src/A.java")),
                Streams.toolUse("m1", "t3", "Read", Map.of("file_path", "../x")));
        assertThat(found)
                .extracting(TraceStep::target)
                .containsExactly(
                        Optional.of("src/A.java"), Optional.of("(outside the run)"), Optional.of("(outside the run)"));
    }

    @Test
    void grepAndGlobShowPatternAndPath() {
        assertThat(target(tool("Grep", Map.of("pattern", "class \\w+Service", "path", RUN + "/polymon"))))
                .contains("class \\w+Service in polymon");
        assertThat(target(tool("Glob", Map.of("pattern", "**/*.java")))).contains("**/*.java");
        assertThat(target(tool("Glob", Map.of("pattern", "*.yaml", "path", "/etc"))))
                .contains("*.yaml in (outside the run)");
    }

    @Test
    void aTenKilobyteGrepPatternIsCutAndItsPathStillShows() {
        String pattern = "a|".repeat(5_000);
        TraceStep step = tool("Grep", Map.of("pattern", pattern, "path", RUN + "/src"));

        String target = step.target().orElseThrow();
        assertThat(target.codePointCount(0, target.length())).isLessThanOrEqualTo(TraceSteps.TARGET_MAX);
        assertThat(target).startsWith("a|a|").contains("… in src").endsWith(" in src");
        assertThat(step.outcome()).isEmpty();
    }

    @Test
    void bashShowsTheFirstLineCleanedAndCutAt120() {
        TraceStep ansi =
                tool("Bash", Map.of("command", "\u001B[31mrm\u001B[0m -rf \u001B]0;title\u0007/tmp/x\nsecond line"));
        assertThat(ansi.target()).contains("rm -rf /tmp/x");

        TraceStep longOne = tool("Bash", Map.of("command", "echo " + "y".repeat(500), "description", "secret"));
        assertThat(longOne.target().orElseThrow()).hasSize(TraceSteps.BASH_MAX).endsWith("…");

        TraceStep onlyEscapes = tool("Bash", Map.of("command", "\u001B[2J\u001B[H"));
        assertThat(onlyEscapes.target()).isEmpty();
        assertThat(onlyEscapes.tool()).contains("Bash");
    }

    @Test
    void skillShowsItsNameAndOtherToolsTheirNameOnly() {
        assertThat(target(tool("Skill", Map.of("skill", "code-review", "args", "--pr 1"))))
                .contains("code-review");
        TraceStep mcp = tool("mcp__skeptic__source", Map.of("path", "/Users/x/secret", "sha", "abc"));
        assertThat(mcp.tool()).contains("mcp__skeptic__source");
        assertThat(mcp.target()).isEmpty();
        assertThat(mcp.kind()).isEqualTo(Kind.TOOL);
        TraceStep other = tool("TodoWrite", Map.of("todos", List.of("a")));
        assertThat(other.target()).isEmpty();
    }

    @Test
    void submissionsCarryTheFindingIdTitleHintKindAndDisposition() {
        TraceStep finding = tool(
                "mcp__skeptic__submit_finding",
                Map.of("id", "18315-B1", "title", "Tenant leak", "severity", "B", "anchors", List.of()));
        assertThat(finding.kind()).isEqualTo(Kind.SUBMISSION);
        assertThat(finding.findingId()).contains("18315-B1");
        assertThat(finding.target()).contains("18315-B1 Tenant leak");

        TraceStep hint = tool("mcp__skeptic__submit_hint", Map.of("kind", "intent", "text", "long text"));
        assertThat(hint.kind()).isEqualTo(Kind.SUBMISSION);
        assertThat(hint.target()).contains("intent");
        assertThat(hint.findingId()).isEmpty();

        TraceStep disposition = tool(
                "mcp__skeptic__submit_disposition",
                Map.of("id", "18315-W2", "disposition", "fixed", "rationale", "it was"));
        assertThat(disposition.kind()).isEqualTo(Kind.SUBMISSION);
        assertThat(disposition.findingId()).contains("18315-W2");
        assertThat(disposition.target()).contains("18315-W2 fixed");

        // Only Skeptic's server makes a submission
        assertThat(tool("mcp__other__submit_finding", Map.of("id", "X", "title", "t"))
                        .kind())
                .isEqualTo(Kind.TOOL);
        assertThat(run(Streams.toolUse("m1", "t1", "mcp__skeptic__submit_hint", Map.of("kind", "k")))
                        .getFirst()
                        .type())
                .isEqualTo("submission");
    }

    @Test
    void aFindingTitleWithHtmlAndBidiIsCleanedNotEscaped() {
        String title = ("<img src=x onerror=alert(1)> " + u(0x202E) + "gnp.exe" + u(0x202C) + " " + u(0x2066) + "iso"
                + u(0x2069) + " " + u(0x200F) + "mark");
        TraceStep step = tool(
                "mcp__skeptic__submit_finding",
                Map.of("id", ("18315-B1" + u(0x202E) + "<b>"), "title", title + "x".repeat(400)));

        String target = step.target().orElseThrow();
        assertThat(target).startsWith("18315-B1<b> <img src=x onerror=alert(1)> gnp.exe iso mark");
        assertThat(target)
                .doesNotContain(
                        ("" + u(0x202E)),
                        ("" + u(0x202C)),
                        ("" + u(0x2066)),
                        ("" + u(0x2069)),
                        ("" + u(0x200F)),
                        "&lt;");
        assertThat(target.codePointCount(0, target.length())).isEqualTo(TraceSteps.TARGET_MAX);
        // The id is a token: no markup, no bidi
        assertThat(step.findingId()).contains("18315-B1__b_");
    }

    @Test
    void toolNamesAndIdsAreSafeTokens() {
        List<TraceSteps.Emitted> emitted = run(Streams.toolUse(
                "m1", "toolu_<script>" + "9".repeat(300), ("Bash" + u(0x202E) + "<b>") + "x".repeat(200), Map.of()));
        TraceStep step = emitted.getFirst().step();
        assertThat(step.tool().orElseThrow()).hasSize(TraceSteps.TOOL_MAX).startsWith("Bash__b_xx");
        assertThat(step.toolUseId().orElseThrow())
                .hasSize(TraceSteps.TOOL_USE_ID_MAX)
                .startsWith("toolu__script_9");
        assertThat(emitted.getFirst().summary()).isEqualTo(step.tool().orElseThrow());
    }

    @Test
    void oddInputIsShownAsLessNeverAnError() {
        List<TraceStep> found = tools(
                Streams.init(RUN, "claude-haiku-5-5"),
                Streams.toolUse("m1", "t1", "Read", Map.of("file_path", 42)),
                Streams.toolUse("m1", "t2", "Read", Map.of("file_path", "bad\u0000path")),
                Streams.toolUse("m1", "t3", "Grep", Map.of()),
                Streams.toolUse("m1", "t4", "mcp__skeptic__submit_finding", Map.of("id", List.of(1))),
                Streams.assistant(
                        "m1",
                        List.of(Map.of("type", "tool_use", "id", "t5", "name", "Read", "input", "not an object")),
                        Map.of()));
        assertThat(found).hasSize(5);
        assertThat(found)
                .extracting(TraceStep::target)
                .containsExactly(
                        Optional.empty(), Optional.of("badpath"), Optional.empty(), Optional.empty(), Optional.empty());
        assertThat(found.get(3).findingId()).isEmpty();
    }

    @Test
    void aToolResultUpdatesItsStepWithTheOutcome() {
        List<TraceSteps.Emitted> emitted = run(
                Streams.init(RUN, "claude-haiku-5-5"),
                Streams.toolUse("m1", "t1", "Read", Map.of("file_path", RUN + "/a")),
                Streams.toolResult("t1", false),
                Streams.toolUse("m2", "t2", "Bash", Map.of("command", "curl x")),
                Streams.denied("t2"),
                Streams.toolResult("t2", true),
                Streams.toolUse("m3", "t3", "Read", Map.of("file_path", "/nope")),
                Streams.toolResult("t3", true),
                Streams.toolResult("t-unknown", false));

        List<TraceSteps.Emitted> results =
                emitted.stream().filter(e -> e.type().equals("tool-result")).toList();
        assertThat(results)
                .extracting(e -> e.step().outcome().orElseThrow())
                .containsExactly(Outcome.OK, Outcome.DENIED, Outcome.ERROR, Outcome.OK);
        assertThat(results)
                .extracting(e -> e.step().toolUseId().orElseThrow())
                .containsExactly("t1", "t2", "t3", "t-unknown");
        assertThat(results)
                .extracting(TraceSteps.Emitted::summary)
                .containsExactly("Read ok", "Bash denied", "Read error", "tool ok");
        // The update repeats the step it updates: turn, tool and target
        assertThat(results.getFirst().step().turn()).isEqualTo(1);
        assertThat(results.getFirst().step().target()).contains("a");
        assertThat(results.get(1).step().turn()).isEqualTo(2);
        assertThat(results.getLast().step().tool()).isEmpty();
    }

    @Test
    void assistantTextIsCutAt200AndThinkingIsNeverShown() {
        List<TraceSteps.Emitted> emitted = run(
                Streams.assistant(
                        "m1",
                        List.of(
                                Map.of("type", "thinking", "thinking", "private reasoning"),
                                Map.of("type", "text", "text", "Line one\n\u001B[1mbold\u001B[0m " + "z".repeat(400))),
                        Map.of("input_tokens", 1, "output_tokens", 1)),
                Streams.text("m2", (" " + u(0x202E) + " ")));

        List<TraceSteps.Emitted> texts =
                emitted.stream().filter(e -> e.type().equals("text")).toList();
        assertThat(texts).hasSize(1);
        String target = texts.getFirst().step().target().orElseThrow();
        assertThat(target)
                .startsWith("Line one\nbold zzz")
                .hasSize(TraceSteps.TEXT_MAX)
                .endsWith("…");
        assertThat(texts.getFirst().step().kind()).isEqualTo(Kind.TEXT);
        assertThat(emitted)
                .noneSatisfy(e -> assertThat(e.step().toDetail().toString()).contains("private"));
    }

    @Test
    void usageIsCumulativeAcrossTurnsAndCountedOncePerMessage() {
        Map<String, Object> first = new LinkedHashMap<>(Map.of(
                "input_tokens",
                1_000_000,
                "output_tokens",
                10,
                "cache_read_input_tokens",
                0,
                "cache_creation_input_tokens",
                0));
        Map<String, Object> firstLater = new LinkedHashMap<>(first);
        firstLater.put("output_tokens", 1_000_000);
        List<TraceSteps.Emitted> emitted = run(
                Streams.init(RUN, "claude-haiku-5-5"),
                Streams.assistant("m1", List.of(Map.of("type", "text", "text", "a")), first),
                // The same message's next block repeats its usage: no new step
                Streams.assistant("m1", List.of(Map.of("type", "text", "text", "b")), first),
                // and a later block of it updates it, replacing the turn's usage
                Streams.assistant("m1", List.of(Map.of("type", "text", "text", "c")), firstLater),
                Streams.toolResult("x", false),
                Streams.assistant(
                        "m1",
                        List.of(Map.of("type", "text", "text", "d")),
                        Map.of(
                                "input_tokens",
                                0,
                                "cache_read_input_tokens",
                                1_000_000,
                                "output_tokens",
                                0,
                                "cache_creation_input_tokens",
                                1_000_000)));

        List<TraceStep> usage = emitted.stream()
                .map(TraceSteps.Emitted::step)
                .filter(s -> s.kind() == Kind.USAGE)
                .toList();
        assertThat(usage).hasSize(3);
        assertThat(usage).extracting(TraceStep::turn).containsExactly(1, 1, 2);
        assertThat(usage).extracting(s -> s.tokensIn().getAsLong()).containsExactly(1_000_000L, 1_000_000L, 3_000_000L);
        assertThat(usage).extracting(s -> s.tokensOut().getAsLong()).containsExactly(10L, 1_000_000L, 1_000_001L);
        // Haiku 5.5: 0.10 in, 0.50 out, 0.125 cache write, 0.01 cache read per million. The second turn's text "d"
        // counts as one output token, since its message reported none (UX4-1)
        assertThat(usage.get(0).costUsd().getAsDouble()).isCloseTo(0.100005, within());
        assertThat(usage.get(1).costUsd().getAsDouble()).isCloseTo(0.60, within());
        assertThat(usage.get(2).costUsd().getAsDouble()).isCloseTo(0.60 + 0.125 + 0.01 + 0.0000005, within());
        assertThat(usage).allSatisfy(s -> assertThat(s.estimated()).contains(true));
        assertThat(steps.turns()).isEqualTo(2);
    }

    @Test
    void aModelWithoutAPriceGetsTokensAndNoEstimate() {
        TraceSteps unpriced = new TraceSteps(new TracePrices(Map.of("claude-x", new PriceTable.Price(1, 1, 1, 1))));
        List<TraceSteps.Emitted> emitted = new ArrayList<>();
        for (StreamEvent event : Streams.parse(
                List.of(Streams.init(RUN, "claude-haiku-5-5"), Streams.text("m1", "a"), Streams.result(1, 0.5)))) {
            emitted.addAll(unpriced.on(event));
        }
        TraceStep usage = emitted.stream()
                .map(TraceSteps.Emitted::step)
                .filter(s -> s.kind() == Kind.USAGE)
                .findFirst()
                .orElseThrow();
        assertThat(usage.tokensIn()).hasValue(10);
        assertThat(usage.costUsd()).isEmpty();
        assertThat(usage.estimated()).isEmpty();
        assertThat(usage.toDetail()).doesNotContainKeys("costUsd", "estimated");
        TraceStep result = emitted.getLast().step();
        assertThat(result.costUsd()).hasValue(0.5);
        assertThat(result.estimated()).contains(false);
    }

    @Test
    void theResultCarriesTheRealCostTurnsAndSubtype() {
        List<TraceSteps.Emitted> emitted = run(Streams.text("m1", "a"), Streams.result(7, 1.25));
        TraceSteps.Emitted result = emitted.getLast();
        assertThat(result.type()).isEqualTo("result");
        assertThat(result.summary()).isEqualTo("success, 7 turns, $1.2500");
        assertThat(result.step().toDetail())
                .containsExactly(
                        Map.entry("turn", 7L),
                        Map.entry("kind", "RESULT"),
                        Map.entry("target", "success"),
                        Map.entry("tokensIn", 100L),
                        Map.entry("tokensOut", 50L),
                        Map.entry("costUsd", 1.25),
                        Map.entry("estimated", false));
    }

    @Test
    void everyDetailFitsTheEventStoreEvenAtItsLimits() {
        String wide = "😀".repeat(1_000); // four bytes each in UTF-8
        List<TraceSteps.Emitted> emitted = run(
                Streams.init(RUN, "claude-haiku-5-5"),
                Streams.toolUse(
                        "m1", "t".repeat(500), "mcp__skeptic__submit_finding", Map.of("id", wide, "title", wide)),
                Streams.toolUse("m1", "t2", "Grep", Map.of("pattern", wide, "path", RUN + "/" + wide)),
                Streams.text("m2", wide + "\"\\".repeat(500)),
                Streams.toolResult("t".repeat(500), false));
        for (TraceSteps.Emitted e : emitted) {
            String json = Streams.JSON.writeValueAsString(e.step().toDetail());
            assertThat(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                    .as(e.type())
                    .isLessThanOrEqualTo(2048);
            e.step()
                    .target()
                    .ifPresent(t ->
                            assertThat(t.codePointCount(0, t.length())).isLessThanOrEqualTo(TraceSteps.TARGET_MAX));
        }
    }

    private static org.assertj.core.data.Offset<Double> within() {
        return org.assertj.core.data.Offset.offset(1e-9);
    }

    /** One code point, so that no bidi control is ever written literally in this file. */
    private static String u(int codePoint) {
        return Character.toString(codePoint);
    }
}
