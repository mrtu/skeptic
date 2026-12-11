package dev.joao.skeptic.app.api.findings;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.findings.FindingJson.LinesJson;
import dev.joao.skeptic.app.api.findings.FindingJson.ReopenAs;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.findings.rollback.RollbackPlan;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** The contract's history schemas (THR §4, §5): events, their snapshots, the PR's activity and rollback plans. */
public final class HistoryJson {
    private HistoryJson() {}

    /** The contract's {@code Actor}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ActorJson(Actor.Kind kind, Optional<String> id) {}

    /** The contract's {@code FindingSnapshot}. Text quotes the review file and the agent: untrusted. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record SnapshotJson(
            FindingStatus status,
            Severity severity,
            Optional<String> fileId,
            FindingOrigin origin,
            String title,
            Optional<String> where,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule,
            Optional<AnchorJson> anchor,
            boolean truncated) {}

    /** The primary anchor of a snapshot, with what a re-review did to it. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record AnchorJson(String commit, String path, Side side, LinesJson lines, Optional<String> state) {}

    /** The contract's {@code FindingEvent.refs}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record RefsJson(
            Optional<String> edit,
            Optional<String> message,
            Optional<String> job,
            Optional<String> logEntry,
            Optional<String> rollbackOf) {}

    /**
     * The contract's {@code FindingEvent}. Reason, snapshots and the edit's payload are untrusted.
     *
     * @param edit the edit {@code refs.edit} names, with what it does: a pending edit changes no stored field, so on
     *     an edit event the snapshots alone cannot say what the edit did (wave THR review, T7-2)
     * @param revertible the event changed the finding's state as the user sees it: its stored fields, or what its
     *     pending edits do. An event that only swapped pending edits for ones that do the same is not
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record EventJson(
            String id,
            String finding,
            int pr,
            Instant at,
            ActorJson actor,
            EventOperation operation,
            Optional<String> reason,
            Optional<String> head,
            Optional<SnapshotJson> before,
            Optional<SnapshotJson> after,
            RefsJson refs,
            boolean backfilled,
            boolean revertible,
            Optional<EditJson> edit) {}

    /**
     * The edit an event names: its kind, its payload as {@code PendingEdit.payload} has it, and who started it.
     * Pending, closed or a proposal still waiting.
     */
    public record EditJson(String id, String kind, Map<String, Object> payload, EditOrigin origin) {}

    /** The edits an event may name, by id: a finding's or a PR's, pending, closed and proposed. */
    public static final class Edits {
        private final Map<EditId, PendingEdit> byId = new HashMap<>();
        private final ReopenAs reopenAs;

        public Edits(List<PendingEdit> pending, List<ClosedEdit> closed, List<Proposal> proposals, ReopenAs reopenAs) {
            this.reopenAs = reopenAs;
            pending.forEach(e -> byId.put(e.id(), e));
            closed.forEach(c -> byId.putIfAbsent(c.edit().id(), c.edit()));
            proposals.forEach(p -> byId.putIfAbsent(p.edit().id(), p.edit()));
        }

        Optional<PendingEdit> of(EditId id) {
            return Optional.ofNullable(byId.get(id));
        }

        Optional<EditJson> json(Optional<EditId> id) {
            return id.flatMap(this::of)
                    .map(e -> new EditJson(
                            e.id().value(),
                            FindingJson.editKind(e),
                            FindingJson.PendingEditJson.payload(e.payload(), reopenAs),
                            e.origin()));
        }
    }

    /** The contract's {@code ActivityItem}: a finding's event or one of the PR's review runs. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ActivityItemJson(String type, Instant at, Optional<EventJson> event, Optional<ReviewRunJson> run) {}

    /** The contract's {@code Activity}: a page, newest first, and the cursor of the next. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ActivityJson(List<ActivityItemJson> items, Optional<String> next) {}

    /** The contract's {@code RollbackStep}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record StepJson(String action, String kind, Optional<Map<String, Object>> payload, Optional<String> edit) {}

    /** The contract's {@code RollbackPlan}. */
    public record PlanJson(String to, List<StepJson> edits, List<String> approximations, String planSha256) {}

    /** The contract's {@code RollbackApplied}. */
    public record AppliedJson(String event, List<FindingJson.PendingEditJson> edits) {}

    static EventJson event(FindingEvent e, Edits edits) {
        return new EventJson(
                e.id(),
                e.finding().value(),
                e.pr().value(),
                e.at(),
                new ActorJson(e.actor().kind(), e.actor().id()),
                e.operation(),
                e.reason(),
                e.head().map(CommitSha::hex),
                e.before().map(HistoryJson::snapshot),
                e.after().map(HistoryJson::snapshot),
                refs(e.refs()),
                e.backfilled(),
                revertible(e, edits),
                edits.json(e.refs().edit()));
    }

    /**
     * Whether "Revert to here" means something: the event changed the stored fields, or what the finding's pending
     * edits do, which a rollback takes as part of its state. The store does not change when an edit is made, undone,
     * replaced or accepted, so on those events only the pending edits tell (wave THR review, T7-2). A pending edit not
     * found is taken as a change.
     */
    static boolean revertible(FindingEvent e, Edits edits) {
        if (!e.revertible() || e.before().isEmpty() || e.after().isEmpty()) {
            return e.revertible();
        }
        FindingSnapshot before = e.before().get();
        FindingSnapshot after = e.after().get();
        if (!stored(before).equals(stored(after))) {
            return true;
        }
        Optional<Map<EditPayload, Long>> then = doing(before, edits);
        Optional<Map<EditPayload, Long>> now = doing(after, edits);
        return then.isEmpty() || now.isEmpty() || !then.get().equals(now.get());
    }

    /** A snapshot's stored fields, without its pending edits. */
    private static FindingSnapshot stored(FindingSnapshot s) {
        return new FindingSnapshot(
                s.status(),
                s.severity(),
                s.fileId(),
                s.origin(),
                s.title(),
                s.where(),
                s.what(),
                s.failure(),
                s.rule(),
                s.anchor(),
                s.truncated());
    }

    /** What a snapshot's pending edits do, counted, or empty when one of them is not found. */
    private static Optional<Map<EditPayload, Long>> doing(FindingSnapshot s, Edits edits) {
        Map<EditPayload, Long> out = new HashMap<>();
        for (EditId id : s.pendingEdits().orElse(List.of())) {
            Optional<PendingEdit> edit = edits.of(id);
            if (edit.isEmpty()) {
                return Optional.empty();
            }
            out.merge(edit.get().payload(), 1L, Long::sum);
        }
        return Optional.of(out);
    }

    static SnapshotJson snapshot(FindingSnapshot s) {
        return new SnapshotJson(
                s.status(),
                s.severity(),
                s.fileId().map(FindingFileId::toString),
                s.origin(),
                s.title(),
                s.where(),
                s.what(),
                s.failure(),
                s.rule(),
                s.anchor()
                        .map(a -> new AnchorJson(
                                a.commit().hex(),
                                a.path().value(),
                                a.side(),
                                new LinesJson(a.lines().start(), a.lines().end()),
                                a.state().map(HistoryJson::state))),
                s.truncated());
    }

    /** The contract's {@code AnchorState} for what a re-review did to an anchor. */
    static String state(AnchorStatus status) {
        return switch (status) {
            case MAPPED -> "UNCHANGED";
            case MOVED -> "MOVED";
            case LOST -> "LOST";
        };
    }

    static RefsJson refs(EventRefs r) {
        return new RefsJson(
                r.edit().map(EditId::value), r.message(), r.job().map(j -> j.value()), r.logEntry(), r.rollbackOf());
    }

    static PlanJson plan(RollbackPlan plan, ReopenAs reopenAs) {
        return new PlanJson(
                plan.to(),
                plan.steps().stream().map(s -> step(s, reopenAs)).toList(),
                plan.approximations(),
                plan.planSha256());
    }

    static StepJson step(RollbackPlan.Step step, ReopenAs reopenAs) {
        String kind = step.kind().name().toLowerCase(Locale.ROOT);
        return switch (step) {
            case RollbackPlan.Step.Undo undo ->
                new StepJson(
                        "UNDO", kind, Optional.empty(), Optional.of(undo.edit().value()));
            case RollbackPlan.Step.Create create ->
                new StepJson(
                        "CREATE",
                        kind,
                        Optional.of(FindingJson.PendingEditJson.payload(create.payload(), reopenAs)),
                        Optional.empty());
        };
    }
}
