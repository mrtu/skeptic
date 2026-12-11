package dev.joao.skeptic.app.api.findings;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.export.ReopenProbe;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * The contract's {@code Finding}. Title, body and notes come from the review file or the agent and are untrusted:
 * they leave only as JSON strings, for the UI's sanitiser.
 *
 * @param body the finding's block in the review file, without its heading. Absent for a finding not in the file
 * @param introduced absent when nothing said, as for a finding only in the review file
 * @param proposals the agent's proposals still waiting for the user, oldest first (THR §3), never in {@code
 *     pendingEdits}
 * @param threadSize the messages in the finding's thread (THR §1)
 */
@JsonInclude(JsonInclude.Include.NON_ABSENT)
public record FindingJson(
        String key,
        int pr,
        Optional<String> fileId,
        Severity severity,
        String title,
        Optional<String> body,
        Optional<Introduced> introduced,
        FindingOrigin origin,
        FindingStatus status,
        List<AnchorJson> anchors,
        List<FlowJson> flow,
        List<PendingEditJson> pendingEdits,
        List<ClosedEditJson> closedEdits,
        List<PendingEditJson> proposals,
        int threadSize) {

    /** The contract's {@code Anchor}. */
    public record AnchorJson(
            String commit, String path, Side side, LinesJson lines, AnchorRole role, boolean derived) {}

    /** The contract's {@code LineRange}. */
    public record LinesJson(int start, int end) {}

    /** The contract's {@code FlowStep}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record FlowJson(
            Optional<String> symbol, Optional<String> path, OptionalInt line, String note, boolean computed) {}

    /**
     * How a reopen would be exported (contract {@code PendingEdit.payload.reopenAs}, THR §3.3): under its own id when
     * the shared {@link ReopenProbe} says the user's linter takes a closed id back, else added again with a new one.
     */
    public enum ReopenAs {
        SAME_ID,
        NEW_ID;

        /** What the probe says now, without waiting for the linter. */
        public static ReopenAs of(ReopenProbe probe) {
            return probe.sameId().accepted() ? SAME_ID : NEW_ID;
        }
    }

    /**
     * The contract's {@code PendingEdit}: one human edit waiting for export, or one of the agent's proposals waiting for
     * the user ({@code state} {@code PROPOSED}). Payload, rationale and the changes since are untrusted or quote it.
     *
     * @param state {@code PENDING} or {@code PROPOSED}
     * @param origin who started it: the user, the agent's proposal or a rollback
     * @param rationale the agent's rationale, for a proposal or an edit accepted from one
     * @param message the agent's thread message that made the proposal, once its job ended
     * @param proposedBy the {@code ASK} job that made the proposal
     * @param stale for a proposal: the finding changed since it was made
     * @param staleChanges what changed since, when stale
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record PendingEditJson(
            String id,
            String kind,
            Map<String, Object> payload,
            String by,
            Instant createdAt,
            Optional<EditState> state,
            EditOrigin origin,
            Optional<String> rationale,
            Optional<String> message,
            Optional<String> proposedBy,
            Optional<Boolean> stale,
            Optional<List<String>> staleChanges) {

        /** A pending edit, the user's or accepted from a proposal or a rollback. */
        public static PendingEditJson of(PendingEdit edit, ReopenAs reopenAs) {
            return of(edit, Optional.of(EditState.PENDING), reopenAs, Optional.empty(), Optional.empty());
        }

        /** An edit that is no longer pending, as an undo answers it: no state, which would say pending. */
        public static PendingEditJson undone(PendingEdit edit, ReopenAs reopenAs) {
            return of(edit, Optional.empty(), reopenAs, Optional.empty(), Optional.empty());
        }

        /** A proposal waiting for the user, with whether the finding changed since it was made. */
        public static PendingEditJson of(Proposal proposal, ReopenAs reopenAs) {
            return of(
                    proposal.edit(),
                    Optional.of(EditState.PROPOSED),
                    reopenAs,
                    Optional.of(proposal.stale()),
                    proposal.stale() ? Optional.of(proposal.changedSince()) : Optional.empty());
        }

        private static PendingEditJson of(
                PendingEdit edit,
                Optional<EditState> state,
                ReopenAs reopenAs,
                Optional<Boolean> stale,
                Optional<List<String>> changes) {
            return new PendingEditJson(
                    edit.id().value(),
                    editKind(edit),
                    payload(edit.payload(), reopenAs),
                    edit.by(),
                    edit.createdAt(),
                    state,
                    edit.origin(),
                    edit.proposal().map(PendingEdit.Proposed::rationale),
                    edit.proposal().flatMap(PendingEdit.Proposed::message),
                    edit.proposal().map(p -> p.job().value()),
                    stale,
                    changes);
        }

        /** The contract's payload fields for each kind. */
        static Map<String, Object> payload(EditPayload payload, ReopenAs reopenAs) {
            Map<String, Object> out = new LinkedHashMap<>();
            switch (payload) {
                case EditPayload.Add add -> {
                    HumanFinding finding = add.finding();
                    out.put("severity", finding.severity().name());
                    out.put("introduced", finding.introduced().name());
                    text(out, finding.text());
                    HumanFinding.Location at = finding.location();
                    out.put("anchor", anchor(at.commit(), at.path(), at.side(), at.lines()));
                }
                case EditPayload.Accept accept -> {
                    text(out, accept.text());
                    accept.reopens().ifPresent(reason -> {
                        // A reopen: the stored text written back, the log row's reason and how it would be exported
                        out.put("reason", reason);
                        out.put("reopenAs", reopenAs.name());
                    });
                }
                case EditPayload.VoidFinding voided -> out.put("reason", voided.reason());
                case EditPayload.SeverityChange change -> {
                    out.put("from", change.from().name());
                    out.put("severity", change.to().name());
                }
                case EditPayload.Text text -> {
                    text.title().ifPresent(v -> out.put("title", v));
                    text.where().ifPresent(v -> out.put("where", v));
                    text.what().ifPresent(v -> out.put("what", v));
                    text.failure().ifPresent(v -> out.put("failure", v));
                    text.rule().ifPresent(v -> out.put("rule", v));
                    Optional<Anchor> primary = text.primary();
                    if (primary.isPresent()) {
                        // An anchor edit: the new primary anchor, which the Where names
                        Anchor a = primary.get();
                        out.put("anchor", anchor(a.commit(), a.path(), a.side(), a.lines()));
                    } else if (!text.anchors().isEmpty()) {
                        // Evidence: the related anchors it adds
                        out.put(
                                "anchors",
                                text.anchors().stream()
                                        .map(a -> anchor(a.commit(), a.path(), a.side(), a.lines()))
                                        .toList());
                    }
                }
            }
            return out;
        }

        private static Map<String, Object> anchor(CommitSha commit, RepoPath path, Side side, LineRange lines) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("commit", commit.hex());
            out.put("path", path.value());
            out.put("side", side.name());
            out.put("lines", Map.of("start", lines.start(), "end", lines.end()));
            return out;
        }

        private static void text(Map<String, Object> out, FindingText text) {
            out.put("title", text.title());
            out.put("where", text.where());
            out.put("what", text.what());
            text.failure().ifPresent(v -> out.put("failure", v));
            out.put("rule", text.rule());
        }
    }

    /** The contract's {@code kind}: the edit kind in lower case, {@code anchor} and {@code reopen} included. */
    static String editKind(PendingEdit edit) {
        return edit.kind().name().toLowerCase(Locale.ROOT);
    }

    /**
     * The contract's {@code ClosedEdit}: an edit that is no longer pending, how and when it ended (wave M2c review,
     * F13-2). {@code lapsed} with its {@code reason} for one an export closed because the review file had closed its
     * finding, which is how a lapse inside a review's own export reaches the user. A rejected proposal is {@code
     * REJECTED} with the user's {@code rejectReason}. Payload, reason, rationale and reject reason are untrusted.
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ClosedEditJson(
            String id,
            String finding,
            String kind,
            Map<String, Object> payload,
            String by,
            Instant createdAt,
            EditState state,
            boolean lapsed,
            Optional<String> reason,
            String closedBy,
            Instant closedAt,
            Optional<String> exportedBy,
            EditOrigin origin,
            Optional<String> rationale,
            Optional<String> message,
            Optional<String> proposedBy,
            Optional<String> rejectReason) {

        public static ClosedEditJson of(ClosedEdit closed, ReopenAs reopenAs) {
            PendingEdit edit = closed.edit();
            return new ClosedEditJson(
                    edit.id().value(),
                    edit.finding().value(),
                    editKind(edit),
                    PendingEditJson.payload(edit.payload(), reopenAs),
                    edit.by(),
                    edit.createdAt(),
                    closed.state(),
                    closed.lapsed(),
                    closed.reason(),
                    closed.closedBy(),
                    closed.closedAt(),
                    closed.exportedBy().map(JobId::value),
                    edit.origin(),
                    edit.proposal().map(PendingEdit.Proposed::rationale),
                    edit.proposal().flatMap(PendingEdit.Proposed::message),
                    edit.proposal().map(p -> p.job().value()),
                    closed.rejectReason());
        }
    }

    /** What a finding carries beside the store's view: its edits, the proposals waiting and its thread's size. */
    public record Extras(
            List<PendingEditJson> pending,
            List<ClosedEditJson> closed,
            List<PendingEditJson> proposals,
            int threadSize) {
        public static final Extras NONE = new Extras(List.of(), List.of(), List.of(), 0);
    }

    /** A finding with the bodies of the review file's finding blocks, its edits, proposals and thread size. */
    public static FindingJson of(FindingView view, Map<String, String> bodies, Extras extras) {
        Optional<String> fileId = view.fileId().map(FindingFileId::toString);
        return new FindingJson(
                view.key().value(),
                view.pr().value(),
                fileId,
                view.severity(),
                view.title(),
                fileId.map(bodies::get),
                view.introduced(),
                view.origin(),
                view.status(),
                view.anchors().stream().map(FindingJson::anchor).toList(),
                view.flow().stream().map(FindingJson::flow).toList(),
                extras.pending(),
                extras.closed(),
                extras.proposals(),
                extras.threadSize());
    }

    static AnchorJson anchor(Anchor anchor) {
        return new AnchorJson(
                anchor.commit().hex(),
                anchor.path().value(),
                anchor.side(),
                new LinesJson(anchor.lines().start(), anchor.lines().end()),
                anchor.role(),
                anchor.derived());
    }

    static FlowJson flow(FlowStep step) {
        return new FlowJson(
                step.symbol().map(SymbolId::value),
                step.path().map(RepoPath::value),
                step.line(),
                step.note(),
                step.computed());
    }
}
