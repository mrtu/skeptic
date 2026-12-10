package dev.joao.skeptic.workflows.internal.trace;

import static dev.joao.skeptic.workflows.internal.trace.Streams.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.workflows.internal.trace.TraceStep.Kind;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** The trace findings of the wave UXa review (UX4-1 to UX4-6), each pinned by a test. */
class TraceFixesTest {

    private static List<TraceSteps.Emitted> run(TraceSteps steps, String... lines) {
        List<TraceSteps.Emitted> emitted = new ArrayList<>();
        for (StreamEvent event : Streams.parse(List.of(lines))) {
            emitted.addAll(steps.on(event));
        }
        return emitted;
    }

    private static List<TraceStep> usage(List<TraceSteps.Emitted> emitted) {
        return emitted.stream()
                .map(TraceSteps.Emitted::step)
                .filter(s -> s.kind() == Kind.USAGE)
                .toList();
    }

    private static String thinkingTokens(long estimated, long delta) {
        return Streams.line(Map.of(
                "type",
                "system",
                "subtype",
                "thinking_tokens",
                "estimated_tokens",
                estimated,
                "estimated_tokens_delta",
                delta));
    }

    private static TraceStep tool(String name, Map<String, Object> input) {
        TraceSteps steps = new TraceSteps(TracePrices.bundled());
        return run(steps, Streams.init(RUN, "claude-haiku-5-5"), Streams.toolUse("m1", "toolu_1", name, input)).stream()
                .map(TraceSteps.Emitted::step)
                .filter(s -> s.kind() == Kind.TOOL)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void tokensOutCountTheThinkingAndTheBlocksWhileTheStreamReportsOnlyTheirStart() {
        // UX4-1: each streamed event's output_tokens is the count when its block began (5 here)
        TraceSteps steps = new TraceSteps(TracePrices.bundled());
        List<TraceSteps.Emitted> emitted = run(
                steps,
                Streams.init(RUN, "claude-haiku-5-5"),
                thinkingTokens(1_200, 1_200),
                thinkingTokens(2_000, 800),
                Streams.assistant(
                        "m1",
                        List.of(Map.of("type", "thinking", "thinking", "x")),
                        Map.of("input_tokens", 100, "output_tokens", 5)),
                Streams.assistant(
                        "m1",
                        List.of(Map.of("type", "text", "text", "y".repeat(400))),
                        Map.of("input_tokens", 100, "output_tokens", 5)));

        TraceStep last = usage(emitted).getLast();
        // 2,000 thinking tokens and 400 characters of text at about four a token
        assertThat(last.tokensOut()).hasValue(2_100);
        PriceTableCheck.costAtLeast(last, 100, 2_100);

        // The next turn starts its own count, and earlier turns keep theirs
        List<TraceSteps.Emitted> next = run(
                steps,
                Streams.toolResult("t1", false),
                thinkingTokens(40, 40),
                Streams.toolUse("m2", "t2", "Read", Map.of("file_path", "src/A.java")));
        assertThat(usage(next).getLast().tokensOut().getAsLong()).isGreaterThan(2_100 + 40);
    }

    @Test
    void aReportedCountAboveTheEstimateWins() {
        TraceSteps steps = new TraceSteps(TracePrices.bundled());
        List<TraceSteps.Emitted> emitted = run(
                steps,
                Streams.init(RUN, "claude-haiku-5-5"),
                Streams.assistant(
                        "m1",
                        List.of(Map.of("type", "text", "text", "ok")),
                        Map.of("input_tokens", 100, "output_tokens", 900)));

        assertThat(usage(emitted).getLast().tokensOut()).hasValue(900);
    }

    @Test
    void aLaterCallOfTheJobStartsFromTheJobsEarlierTotals() {
        // UX4-2: the review call ended at $12, the repair call resumes the session; its result reports $12.6
        TraceSteps steps = new TraceSteps(TracePrices.bundled(), new TraceSteps.Seed(12.0, 50_000, 4_000, 30), 12.0);
        List<TraceSteps.Emitted> emitted = run(
                steps,
                Streams.init(RUN, "claude-haiku-5-5"),
                Streams.text("m1", "Fixing the lint."),
                Streams.result(2, 12.6));

        TraceStep first = usage(emitted).getFirst();
        assertThat(first.costUsd().getAsDouble()).isGreaterThan(12.0);
        assertThat(first.tokensIn().getAsLong()).isGreaterThan(50_000);
        assertThat(first.tokensOut().getAsLong()).isGreaterThan(4_000);
        assertThat(first.turn()).isEqualTo(31);
        TraceStep result = emitted.getLast().step();
        assertThat(result.kind()).isEqualTo(Kind.RESULT);
        assertThat(result.costUsd()).hasValue(12.6);
        assertThat(result.turn()).isEqualTo(32);
        assertThat(result.tokensIn()).hasValue(50_100);
        assertThat(result.tokensOut()).hasValue(4_050);
    }

    @Test
    void aFreshSessionsResultCostIsAddedToTheJobsEarlierCost() {
        // UX4-2: a call that does not resume reports its own cost only
        TraceSteps steps = new TraceSteps(TracePrices.bundled(), new TraceSteps.Seed(3.0, 10, 10, 1), 0);
        List<TraceSteps.Emitted> emitted = run(steps, Streams.result(1, 0.5));

        assertThat(emitted.getLast().step().costUsd()).hasValue(3.5);
    }

    @Test
    void aNonFiniteResultCostIsNotShownAndDoesNotThrow() {
        TraceSteps steps = new TraceSteps(TracePrices.bundled());
        String infinite = Streams.result(1, 0.5).replace("\"total_cost_usd\":0.5", "\"total_cost_usd\":1e400");

        List<TraceSteps.Emitted> emitted = run(steps, infinite);

        assertThat(emitted).singleElement().satisfies(e -> {
            assertThat(e.type()).isEqualTo("result");
            assertThat(e.step().costUsd()).isEmpty();
            e.step().toDetail();
        });
    }

    @Test
    void cleaningIsBoundedOnHostileInput() {
        // UX4-3: 40,000 C1 string introducers with no terminator took 11 s before
        String hostile = "\u0090".repeat(40_000) + "tail";
        long started = System.nanoTime();

        Optional<String> cleaned = TraceText.clean(hostile, TraceSteps.BASH_MAX);
        Optional<String> first = TraceText.firstLine("\u001B]".repeat(40_000), TraceSteps.BASH_MAX);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        assertThat(cleaned).isEmpty();
        assertThat(first.orElse("")).doesNotContain("\u001B");
    }

    @Test
    void secretsAndAbsolutePathsInFreeTextAreNotShown() {
        // UX4-4
        String home = System.getProperty("user.home");
        assertThat(tool("Bash", Map.of("command", "curl -H 'Authorization: Bearer tok-123' https://example.com"))
                        .target()
                        .orElseThrow())
                .doesNotContain("tok-123")
                .contains("curl -H 'Authorization: [redacted]");
        assertThat(tool("Bash", Map.of("command", "GH_TOKEN=ghp_abcdefghijklmnopqrstuvwxyz0123 gh api x"))
                        .target()
                        .orElseThrow())
                .doesNotContain("ghp_abcdefghijklmnopqrstuvwxyz0123");
        assertThat(tool("Bash", Map.of("command", "cat " + home + "/.aws/credentials"))
                        .target()
                        .orElseThrow())
                .isEqualTo("cat ~/.aws/credentials");
        assertThat(tool("Bash", Map.of("command", "ls /runs/01JOB/control/bin")).target())
                .contains("ls (run)/control/bin");
        assertThat(tool("Glob", Map.of("pattern", "/runs/01JOB/control/**")).target())
                .contains("(run)/control/**");
        assertThat(tool("Read", Map.of("file_path", "~/.ssh/id_rsa")).target()).contains(RunPaths.OUTSIDE);
    }

    @Test
    void lineSeparatorsAndInvisibleFormatCharactersDoNotPass() {
        // UX4-5
        assertThat(TraceText.firstLine("echo ok curl evil", 120)).contains("echo ok");
        assertThat(TraceText.firstLine("echo ok curl evil", 120)).contains("echo ok");
        assertThat(TraceText.clean("a​b﻿c­d" + Character.toString(0xE0041) + "ef", 120))
                .contains("abcdef");
    }

    @Test
    void aWaitingUsageGoesOutWhenTheCallEnds() {
        // UX4-6: a cancelled call, or one stopped by the cost cap, sends no later step
        List<StepRate.Pending> sent = new ArrayList<>();
        Instant at = Instant.parse("2026-12-10T10:00:00Z");
        StepRate rate = new StepRate(p -> {
            sent.add(p);
            return at;
        });
        for (int i = 0; i < StepRate.MAX_PER_SECOND + 5; i++) {
            rate.offer(pending(Kind.USAGE, i));
        }
        assertThat(sent).hasSize(StepRate.MAX_PER_SECOND);
        assertThat(rate.waiting()).isPresent();

        rate.finish();

        assertThat(sent).hasSize(StepRate.MAX_PER_SECOND + 1);
        assertThat(sent.getLast().traceOffset()).isEqualTo(StepRate.MAX_PER_SECOND + 4);
        assertThat(rate.waiting()).isEmpty();
        rate.finish();
        assertThat(sent).hasSize(StepRate.MAX_PER_SECOND + 1);
    }

    @Test
    void aResultDropsTheWaitingUsage() {
        List<StepRate.Pending> sent = new ArrayList<>();
        Instant at = Instant.parse("2026-12-10T10:00:00Z");
        StepRate rate = new StepRate(p -> {
            sent.add(p);
            return at;
        });
        for (int i = 0; i < StepRate.MAX_PER_SECOND + 5; i++) {
            rate.offer(pending(Kind.USAGE, i));
        }

        rate.offer(pending(Kind.RESULT, 99));
        rate.finish();

        assertThat(sent.getLast().step().step().kind()).isEqualTo(Kind.RESULT);
        assertThat(sent.stream().filter(p -> p.step().step().kind() == Kind.USAGE))
                .hasSize(StepRate.MAX_PER_SECOND);
    }

    private static StepRate.Pending pending(Kind kind, long offset) {
        TraceStep step = kind == Kind.USAGE
                ? TraceStep.of(1, kind).withUsage(offset, offset, OptionalDouble.empty(), true)
                : TraceStep.of(1, kind);
        return new StepRate.Pending(
                new TraceSteps.Emitted(kind.name().toLowerCase(java.util.Locale.ROOT), "s", step), offset);
    }

    /** The estimate prices the output it counts. */
    private static final class PriceTableCheck {
        static void costAtLeast(TraceStep step, long in, long out) {
            var price = TracePrices.bundled().of("claude-haiku-5-5").orElseThrow();
            double atLeast = TracePrices.cost(price, in, out, 0, 0) * 0.999;
            assertThat(step.costUsd().getAsDouble()).isGreaterThanOrEqualTo(atLeast);
        }
    }
}
