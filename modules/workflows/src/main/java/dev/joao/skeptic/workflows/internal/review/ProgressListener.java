package dev.joao.skeptic.workflows.internal.review;

import dev.joao.skeptic.ai.runner.RunListener;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.SystemInitEvent;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Turns the runner's stream into job events: one per tool call, plus the process start and canary hits. Text and
 * tokens are not forwarded. Tool names come from the model, so they are cut to a safe token before they are shown.
 * The session id of {@code system/init} goes to {@code onSession} as soon as it arrives, so it is stored even if the
 * app stops before the call ends.
 */
public final class ProgressListener implements RunListener {
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9_.:-]");

    private final JobEvents events;
    private final JobId job;
    private final Consumer<String> onSession;

    public ProgressListener(JobEvents events, JobId job, Consumer<String> onSession) {
        this.events = events;
        this.job = job;
        this.onSession = onSession;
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
        if (event instanceof AssistantMessageEvent assistant) {
            for (AssistantMessageEvent.ContentBlock block : assistant.content()) {
                if (block instanceof AssistantMessageEvent.ToolUseBlock tool) {
                    events.emit(job, "tool-use", safe(tool.name()), OptionalLong.of(entry.offset()));
                }
            }
        }
    }

    @Override
    public void onCanaryHit(RunOutcome.CanaryHit hit) {
        events.emit(job, "canary-hit", "sandbox canary reached " + hit.phase() + (hit.fatal() ? ", fatal" : ""));
    }

    static String safe(String name) {
        String cleaned = UNSAFE.matcher(name).replaceAll("_");
        return cleaned.length() > 80 ? cleaned.substring(0, 80) : cleaned;
    }
}
