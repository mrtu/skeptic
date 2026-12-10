package dev.joao.skeptic.workflows.internal.review;

import static dev.joao.skeptic.workflows.internal.trace.Streams.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.workflows.internal.trace.StepRate;
import dev.joao.skeptic.workflows.internal.trace.Streams;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/**
 * The listener's job events: each step with its {@code TraceStep} detail and trace offset, the session id at once,
 * and at most 20 events a second by coalescing usage (UX-4).
 */
class ProgressListenerTest {

    private static final JobId JOB = JobId.of("01JAAAAAAAAAAAAAAAAAAAAAAA");

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T10:00:00Z"));
    private final RecordingJobEvents events = new RecordingJobEvents(clock);
    private final List<String> sessions = new ArrayList<>();
    private final ProgressListener listener = new ProgressListener(events, JOB, sessions::add);

    private void feed(String... lines) {
        for (StreamEvent event : Streams.parse(List.of(lines))) {
            listener.onEvent(event, new IndexEntry(1_000 + event.offset(), event.length(), "x", Optional.empty()));
        }
    }

    @Test
    void stepsBecomeEventsWithTheirDetailAndTraceOffset() {
        listener.onStarted(42);
        feed(
                Streams.init(RUN, "claude-haiku-5-5"),
                Streams.toolUse("m1", "t1", "Read", Map.of("file_path", RUN + "/src/A.java")),
                Streams.toolResult("t1", false),
                Streams.toolUse("m2", "t2", "mcp__skeptic__submit_finding", Map.of("id", "1-B1", "title", "Leak")),
                Streams.text("m3", "Done."),
                Streams.result(3, 0.42));
        listener.onCanaryHit(new RunOutcome.CanaryHit(Instant.EPOCH, RunOutcome.CanaryHit.Phase.DURING_BASH, true));

        assertThat(sessions).containsExactly("s-1");
        List<JobEvent> all = events.events();
        assertThat(all)
                .extracting(JobEvent::type)
                .containsExactly(
                        "claude-started",
                        "tool-use",
                        "usage",
                        "tool-result",
                        "submission",
                        "usage",
                        "text",
                        "usage",
                        "result",
                        "canary-hit");
        assertThat(all.getFirst().detail()).isEmpty();
        assertThat(all.getLast().detail()).isEmpty();

        JobEvent read = all.get(1);
        assertThat(read.summary()).isEqualTo("Read");
        assertThat(read.traceOffset()).isPresent();
        assertThat(read.traceOffset().getAsLong()).isGreaterThanOrEqualTo(1_000);
        assertThat(read.detail().orElseThrow())
                .containsExactly(
                        Map.entry("turn", 1L),
                        Map.entry("kind", "TOOL"),
                        Map.entry("toolUseId", "t1"),
                        Map.entry("tool", "Read"),
                        Map.entry("target", "src/A.java"));
        assertThat(all.get(3).detail().orElseThrow())
                .containsEntry("outcome", "OK")
                .containsEntry("toolUseId", "t1");
        assertThat(all.get(4).detail().orElseThrow())
                .containsEntry("kind", "SUBMISSION")
                .containsEntry("findingId", "1-B1")
                .containsEntry("target", "1-B1 Leak");
        assertThat(all.get(6).detail().orElseThrow()).containsEntry("target", "Done.");
        assertThat(all.get(7).detail().orElseThrow())
                .containsEntry("kind", "USAGE")
                .containsEntry("tokensIn", 30L)
                .containsEntry("tokensOut", 31L)
                .containsEntry("estimated", true);
        assertThat(all.get(8).detail().orElseThrow())
                .containsEntry("kind", "RESULT")
                .containsEntry("turn", 3L)
                .containsEntry("costUsd", 0.42)
                .containsEntry("estimated", false);
    }

    @Test
    void aBurstOf500UsageEventsIsCoalescedTo20ASecond() {
        List<String> burst = new ArrayList<>();
        burst.add(Streams.init(RUN, "claude-haiku-5-5"));
        for (int i = 1; i <= 500; i++) {
            burst.add(Streams.assistant(
                    "m" + i,
                    List.of(Map.of("type", "thinking", "thinking", "x")),
                    Map.of("input_tokens", 1, "output_tokens", 1)));
        }
        feed(burst.toArray(String[]::new));

        List<JobEvent> usage = ofType("usage");
        assertThat(usage).hasSize(StepRate.MAX_PER_SECOND);
        assertThat(usage)
                .extracting(e -> e.detail().orElseThrow().get("tokensIn"))
                .containsExactly(
                        java.util.stream.LongStream.rangeClosed(1, 20).boxed().toArray());

        // Nothing but the burst's first 20 went out: the rest wait as one step
        assertThat(events.events()).hasSize(StepRate.MAX_PER_SECOND);

        // A second later the next step goes out and finds room: the waiting usage, the latest of the burst, follows
        // it, then the new message's own
        clock.advance(Duration.ofSeconds(1));
        feed(Streams.toolUse("m501", "t1", "Bash", Map.of("command", "ls")));
        List<JobEvent> after = events.events().subList(20, events.events().size());
        assertThat(after).extracting(JobEvent::type).containsExactly("tool-use", "usage", "usage");
        assertThat(after.get(1).detail().orElseThrow())
                .containsEntry("tokensIn", 500L)
                .containsEntry("turn", 500L);
        assertThat(after.getLast().detail().orElseThrow())
                .containsEntry("tokensIn", 510L)
                .containsEntry("turn", 501L);
    }

    @Test
    void usageStaysAt20ASecondWhileOtherStepsAllGoOutAndTheResultDropsWaitingUsage() {
        // 500 messages over 5 seconds, every tenth with text, so steps keep coming as the clock moves
        for (int i = 1; i <= 500; i++) {
            if (i % 100 == 0) {
                clock.advance(Duration.ofSeconds(1));
            }
            List<Map<String, Object>> content = i % 10 == 0
                    ? List.of(Map.of("type", "text", "text", "t" + i))
                    : List.of(Map.of("type", "thinking", "thinking", "x"));
            feed(Streams.assistant("m" + i, content, Map.of("input_tokens", 1, "output_tokens", 1)));
        }
        feed(Streams.result(500, 1.0));

        List<JobEvent> usage = ofType("usage");
        for (JobEvent event : usage) {
            Instant from = event.at();
            long inWindow = usage.stream()
                    .filter(e -> !e.at().isBefore(from) && e.at().isBefore(from.plusSeconds(1)))
                    .count();
            assertThat(inWindow).isLessThanOrEqualTo(StepRate.MAX_PER_SECOND);
        }
        assertThat(usage).hasSizeGreaterThan(StepRate.MAX_PER_SECOND).hasSizeLessThan(500);
        assertThat(usage.stream().map(JobEvent::at).distinct()).hasSize(6);
        assertThat(ofType("text")).hasSize(50);
        List<JobEvent> all = events.events();
        assertThat(all.getLast().type()).isEqualTo("result");
        assertThat(all.getLast().detail().orElseThrow()).containsEntry("turn", 500L);
    }

    @Test
    void theUsageWaitingWhenTheCallEndsIsStored() {
        // UX4-6: a call cancelled or stopped by the cost cap sends no later step to carry it out
        List<String> burst = new ArrayList<>();
        burst.add(Streams.init(RUN, "claude-haiku-5-5"));
        for (int i = 1; i <= 25; i++) {
            burst.add(Streams.assistant(
                    "m" + i,
                    List.of(Map.of("type", "thinking", "thinking", "x")),
                    Map.of("input_tokens", 1, "output_tokens", 1)));
        }
        feed(burst.toArray(String[]::new));
        assertThat(ofType("usage")).hasSize(StepRate.MAX_PER_SECOND);

        listener.finish();

        assertThat(ofType("usage")).hasSize(StepRate.MAX_PER_SECOND + 1);
        assertThat(ofType("usage").getLast().detail().orElseThrow()).containsEntry("tokensIn", 25L);
    }

    @Test
    void aLaterCallsUsageAddsToTheJobsEarlierTotals() {
        // UX4-2
        ProgressListener later = new ProgressListener(
                events,
                JOB,
                sessions::add,
                dev.joao.skeptic.workflows.internal.trace.TracePrices.bundled(),
                new dev.joao.skeptic.workflows.internal.trace.TraceSteps.Seed(12.0, 1_000, 100, 4),
                12.0);
        for (StreamEvent event :
                Streams.parse(List.of(Streams.text("m1", "Fixing the lint."), Streams.result(1, 12.5)))) {
            later.onEvent(event, new IndexEntry(0, 1, "x", Optional.empty()));
        }

        assertThat(ofType("usage").getFirst().detail().orElseThrow()).containsEntry("turn", 5L);
        assertThat((Double) ofType("usage").getFirst().detail().orElseThrow().get("costUsd"))
                .isGreaterThan(12.0);
        assertThat(ofType("result").getFirst().detail().orElseThrow())
                .containsEntry("costUsd", 12.5)
                .containsEntry("turn", 5L);
    }

    @Test
    void stepsOtherThanUsageAreNeverDropped() {
        List<String> burst = new ArrayList<>();
        for (int i = 1; i <= 60; i++) {
            burst.add(Streams.toolUse("m" + i, "t" + i, "Read", Map.of("file_path", "f" + i)));
            burst.add(Streams.toolResult("t" + i, false));
        }
        feed(burst.toArray(String[]::new));

        assertThat(ofType("tool-use")).hasSize(60);
        assertThat(ofType("tool-result")).hasSize(60);
    }

    @Test
    void aListenerWithAnEventStoreThatKeepsNoDetailStillSendsTheSteps() {
        List<JobEvent> plain = new ArrayList<>();
        ProgressListener old = new ProgressListener(
                (job, type, summary, offset) -> {
                    JobEvent e = new JobEvent(job, plain.size() + 1L, clock.instant(), type, summary, offset);
                    plain.add(e);
                    return e;
                },
                JOB,
                s -> {});
        for (StreamEvent event : Streams.parse(List.of(Streams.toolUse("m1", "t1", "Bash", Map.of("command", "ls"))))) {
            old.onEvent(event, new IndexEntry(0, 1, "assistant", Optional.empty()));
        }
        assertThat(plain).extracting(JobEvent::type).containsExactly("tool-use", "usage");
        assertThat(plain.getFirst().summary()).isEqualTo("Bash");
        assertThat(plain.getFirst().traceOffset()).isEqualTo(OptionalLong.of(0));
    }

    private List<JobEvent> ofType(String type) {
        return events.events().stream().filter(e -> e.type().equals(type)).toList();
    }
}
