package dev.joao.skeptic.workflows.internal.review;

import dev.joao.skeptic.ai.runner.RunListener;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.SystemInitEvent;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.workflows.internal.trace.StepRate;
import dev.joao.skeptic.workflows.internal.trace.TracePrices;
import dev.joao.skeptic.workflows.internal.trace.TraceSteps;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;

/**
 * Turns the runner's stream into job events: the process start, canary hits, and the live agent view's steps
 * (UX §4), each with its {@code TraceStep} as the event's detail and the summary old clients show: a
 * {@code tool-use} or {@code submission} per tool call (its summary the tool's name, cut to a safe token), a
 * {@code tool-result} with its outcome, {@code text}, {@code usage} and {@code result} (see {@link TraceSteps}).
 * {@link StepRate} keeps them to 20 a second by coalescing usage. Thinking and tool inputs are never forwarded. The
 * session id of {@code system/init} goes to {@code onSession} as soon as it arrives, so it is stored even if the app
 * stops before the call ends.
 */
public final class ProgressListener implements RunListener {

    private final JobEvents events;
    private final JobId job;
    private final Consumer<String> onSession;
    private final TraceSteps steps;
    private final StepRate rate;

    public ProgressListener(JobEvents events, JobId job, Consumer<String> onSession) {
        this(events, job, onSession, TracePrices.bundled());
    }

    /** With the price table of the cost estimate. */
    public ProgressListener(JobEvents events, JobId job, Consumer<String> onSession, TracePrices prices) {
        this.events = events;
        this.job = job;
        this.onSession = onSession;
        this.steps = new TraceSteps(prices);
        this.rate = new StepRate(pending -> events.emit(
                        job,
                        pending.step().type(),
                        pending.step().summary(),
                        Optional.of(pending.step().step().toDetail()),
                        OptionalLong.of(pending.traceOffset()))
                .at());
    }

    @Override
    public void onStarted(long pid) {
        events.emit(job, "claude-started", "claude started, pid " + pid);
    }

    @Override
    public void onEvent(StreamEvent event, IndexEntry entry) {
        if (event instanceof SystemInitEvent init && !init.sessionId().isBlank()) {
            onSession.accept(init.sessionId());
        }
        for (TraceSteps.Emitted step : steps.on(event)) {
            rate.offer(new StepRate.Pending(step, entry.offset()));
        }
    }

    @Override
    public void onCanaryHit(RunOutcome.CanaryHit hit) {
        events.emit(job, "canary-hit", "sandbox canary reached " + hit.phase() + (hit.fatal() ? ", fatal" : ""));
    }
}
