package dev.joao.skeptic.app.api.explain;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.JobJson;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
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
 * @param refs the citations the texts make as {@code [[n]]} (REF-4), each built by Skeptic from the index, never from
 *     the agent's text. Empty for an explanation made before refs
 * @param refsDropped how many refs and stage-note edges were dropped because they did not resolve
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
        List<Module> overlay,
        List<Citation> refs,
        int refsDropped) {

    /** One story's explanation. */
    public record Story(String story, String flowSummary, List<StageNote> stageNotes) {}

    /**
     * One stage's note, keyed by the symbol id of the story's tree.
     *
     * @param edge the call of {@code symbol} the note sits on (REF-4), absent for a note on the method
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record StageNote(String symbol, String note, Optional<StageEdge> edge) {}

    /** The contract's {@code ExplanationStageEdge}: a call the index has at the explanation's head. */
    public record StageEdge(String callee, String path, int line, String confidence) {}

    /** The contract's {@code ExplanationCitation}: the number the texts cite it by, and where it points. */
    public record Citation(int n, Ref ref) {}

    /** The contract's {@code CodeRef}: its text form and the same ref spelt out. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Ref(
            String text,
            String commit,
            String side,
            Optional<String> path,
            Optional<Lines> lines,
            Optional<String> symbol,
            Optional<String> callee) {
        static Ref of(CodeRef ref) {
            return new Ref(
                    ref.toString(),
                    ref.commit().hex(),
                    ref.side().name(),
                    ref.path().map(RepoPath::value),
                    ref.lines().map(l -> new Lines(l.start(), l.end())),
                    ref.symbol().map(SymbolId::value),
                    ref.callee().map(SymbolId::value));
        }
    }

    /** The contract's {@code LineRange}. */
    public record Lines(int start, int end) {}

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
                        .toList(),
                e.refs().stream().map(c -> new Citation(c.n(), Ref.of(c.ref()))).toList(),
                e.refsDropped());
    }

    private static Story story(Explanation.Story s) {
        return new Story(
                s.story(),
                s.flowSummary(),
                s.stageNotes().stream()
                        .map(n -> new StageNote(
                                n.symbol(),
                                n.note(),
                                n.edge().map(e -> new StageEdge(e.callee(), e.path(), e.line(), e.confidence()))))
                        .toList());
    }
}
