package dev.joao.skeptic.app.api.explain;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.JobJson;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.workflows.explain.Explanations;
import dev.joao.skeptic.workflows.explain.OutOfDate;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The contract's {@code Explanation} (AI-9): one request with how it stands, the agent's explanation once it ended
 * with one, its cost, its job, and why it is out of date. The explanation's texts are the model's, untrusted: the
 * client shows them as text.
 *
 * @param status {@code REQUESTED}, {@code RUNNING}, or how its job ended
 * @param outOfDate {@code HEAD_CHANGED} and {@code OVERLAY_CHANGED}, empty when it is not
 * @param overlay the modules the stories touch, with the overlay commit the run read
 */
@JsonInclude(JsonInclude.Include.NON_ABSENT)
public record ExplanationJson(
        String id,
        int pr,
        String head,
        String mergeBase,
        String planJob,
        String status,
        Optional<String> reasonCode,
        Optional<String> reason,
        String model,
        String effort,
        Optional<BigDecimal> budgetUsd,
        BigDecimal costUsd,
        Instant requestedAt,
        Optional<Instant> startedAt,
        Optional<Instant> finishedAt,
        Optional<JobJson> job,
        List<Story> stories,
        int dropped,
        List<String> droppedReasons,
        List<OutOfDate> outOfDate,
        List<Module> overlay) {

    /** One story's explanation. */
    public record Story(String story, String flowSummary, List<StageNote> stageNotes) {}

    /** One stage's note, keyed by the symbol id of the story's tree. */
    public record StageNote(String symbol, String note) {}

    /** One overlay module the stories touch, with its commit when it had one. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Module(String module, Optional<String> commit) {}

    static ExplanationJson of(Explanations.Stored e, Optional<JobJson> job, List<OutOfDate> outOfDate) {
        return new ExplanationJson(
                e.id(),
                e.pr().value(),
                e.head().hex(),
                e.mergeBase().hex(),
                e.plan().value(),
                e.status(),
                e.reasonCode(),
                e.reason(),
                e.model(),
                e.effort(),
                e.budgetUsd(),
                BigDecimal.valueOf(e.costUsd()),
                e.requestedAt(),
                e.startedAt(),
                e.finishedAt(),
                job,
                e.stories().stream().map(ExplanationJson::story).toList(),
                e.dropped(),
                e.droppedReasons(),
                outOfDate,
                e.overlay().stream()
                        .map(m -> new Module(m.module(), m.commit()))
                        .toList());
    }

    private static Story story(Explanation.Story s) {
        return new Story(
                s.story(),
                s.flowSummary(),
                s.stageNotes().stream()
                        .map(n -> new StageNote(n.symbol(), n.note()))
                        .toList());
    }
}
