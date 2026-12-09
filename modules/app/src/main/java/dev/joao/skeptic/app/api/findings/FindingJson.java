package dev.joao.skeptic.app.api.findings;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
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
        List<ClosedEditJson> closedEdits) {

    /** The contract's {@code Anchor}. */
    public record AnchorJson(
            String commit, String path, Side side, LinesJson lines, AnchorRole role, boolean derived) {}

    /** The contract's {@code LineRange}. */
    public record LinesJson(int start, int end) {}

    /** The contract's {@code FlowStep}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record FlowJson(
            Optional<String> symbol, Optional<String> path, OptionalInt line, String note, boolean computed) {}

    /** The contract's {@code PendingEdit}: one human edit waiting for export. Payload text is untrusted. */
    public record PendingEditJson(String id, String kind, Map<String, Object> payload, String by, Instant createdAt) {

        public static PendingEditJson of(PendingEdit edit) {
            return new PendingEditJson(
                    edit.id().value(),
                    edit.kind().name().toLowerCase(Locale.ROOT),
                    payload(edit.payload()),
                    edit.by(),
                    edit.createdAt());
        }

        /** The contract's payload fields for each kind. */
        static Map<String, Object> payload(EditPayload payload) {
            Map<String, Object> out = new LinkedHashMap<>();
            switch (payload) {
                case EditPayload.Add add -> {
                    HumanFinding finding = add.finding();
                    out.put("severity", finding.severity().name());
                    out.put("introduced", finding.introduced().name());
                    text(out, finding.text());
                    HumanFinding.Location at = finding.location();
                    out.put(
                            "anchor",
                            Map.of(
                                    "commit", at.commit().hex(),
                                    "path", at.path().value(),
                                    "side", at.side().name(),
                                    "lines",
                                            Map.of(
                                                    "start",
                                                    at.lines().start(),
                                                    "end",
                                                    at.lines().end())));
                }
                case EditPayload.Accept accept -> text(out, accept.text());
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
                }
            }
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

    /**
     * The contract's {@code ClosedEdit}: an edit that is no longer pending, how and when it ended (wave M2c review,
     * F13-2). {@code lapsed} with its {@code reason} for one an export closed because the review file had closed its
     * finding, which is how a lapse inside a review's own export reaches the user. Payload and reason are untrusted.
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
            Optional<String> exportedBy) {

        public static ClosedEditJson of(ClosedEdit closed) {
            PendingEdit edit = closed.edit();
            return new ClosedEditJson(
                    edit.id().value(),
                    edit.finding().value(),
                    edit.kind().name().toLowerCase(Locale.ROOT),
                    PendingEditJson.payload(edit.payload()),
                    edit.by(),
                    edit.createdAt(),
                    closed.state(),
                    closed.lapsed(),
                    closed.reason(),
                    closed.closedBy(),
                    closed.closedAt(),
                    closed.exportedBy().map(JobId::value));
        }
    }

    /** A finding with the bodies of the review file's finding blocks and its pending edits, and no closed ones. */
    public static FindingJson of(FindingView view, Map<String, String> bodies, List<PendingEditJson> pending) {
        return of(view, bodies, pending, List.of());
    }

    /** A finding with the bodies of the review file's finding blocks, its pending edits and its closed ones. */
    public static FindingJson of(
            FindingView view, Map<String, String> bodies, List<PendingEditJson> pending, List<ClosedEditJson> closed) {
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
                pending,
                closed);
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
