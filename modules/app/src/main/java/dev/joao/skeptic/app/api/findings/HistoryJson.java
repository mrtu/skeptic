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
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.findings.rollback.RollbackPlan;
import java.time.Instant;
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

    /** The contract's {@code FindingEvent}. Reason and snapshots are untrusted. */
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
            boolean revertible) {}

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

    static EventJson event(FindingEvent e) {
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
                e.revertible());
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
