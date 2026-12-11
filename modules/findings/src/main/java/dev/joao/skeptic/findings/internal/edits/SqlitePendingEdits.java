package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditOutcome.Refusal;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.internal.CleanText;
import dev.joao.skeptic.findings.internal.FileText;
import dev.joao.skeptic.findings.internal.events.EventScope;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Pending edits in the {@code pending_edit} table (V5). A check that reads git (the lines of an added finding) runs
 * before the transaction, as the submission sink's do (F5-2). Every check of the finding's state runs inside the
 * transaction that writes the edit, so two edits of one finding can't both pass a check only one may.
 */
public final class SqlitePendingEdits implements PendingEdits {
    static final String COLUMNS =
            "id, pr_number, finding_key, kind, payload_json, created_by, created_at, origin, proposed_by_job, message,"
                    + " rationale";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final GitObjects git;
    private final UlidGenerator ids;
    private final Clock clock;
    private final EventScopes events;
    private final ReopenProbe reopen;

    /** Pending edits whose reopens are refused, as no linter was probed: a reopen is offered with a new id. */
    public SqlitePendingEdits(JdbcClient jdbc, TransactionTemplate tx, GitObjects git, UlidGenerator ids, Clock clock) {
        this(jdbc, tx, git, ids, clock, ReopenProbe.refusing());
    }

    /** Pending edits whose reopens under the same id are accepted when {@code reopen} says the linter takes them. */
    public SqlitePendingEdits(
            JdbcClient jdbc,
            TransactionTemplate tx,
            GitObjects git,
            UlidGenerator ids,
            Clock clock,
            ReopenProbe reopen) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.git = git;
        this.ids = ids;
        this.clock = clock;
        this.reopen = reopen;
        this.events = new EventScopes(jdbc, ids);
    }

    /** The state of the finding an edit is for, as the checks need it. */
    record Subject(
            FindingKey key,
            PrNumber pr,
            Severity severity,
            String origin,
            FindingStatus status,
            Optional<String> fileId,
            Optional<String> blockSha256,
            Optional<String> fileText) {
        boolean closed() {
            return ProposalLapses.closed(status);
        }

        boolean inFile() {
            return status == FindingStatus.OPEN || status == FindingStatus.REGRESSED;
        }

        boolean draft() {
            return status == FindingStatus.DRAFT;
        }

        boolean human() {
            return origin.equals(FindingOrigin.HUMAN.name());
        }

        String state() {
            return status.name().toLowerCase(Locale.ROOT);
        }
    }

    @Override
    public EditOutcome accept(FindingKey finding, FindingText text, String by) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        HumanText.checkText(text, problems);
        return inTx(spec(by, EventOperation.EDIT_MADE), history -> {
            Optional<Subject> found = subject(finding);
            if (found.isEmpty()) {
                return notFound(finding);
            }
            Subject s = found.get();
            checkIds(
                    s.pr(),
                    problems,
                    text.title(),
                    text.where(),
                    text.what(),
                    text.failure().orElse(""),
                    text.rule());
            Severity severity = effectiveSeverity(s);
            if (text.failure().isEmpty() && severity != Severity.NIT) {
                problems.add("R012: a finding outside Nitpicks needs a Failure");
            }
            if (!problems.isEmpty()) {
                return invalid(problems);
            }
            if (!s.draft() || s.human()) {
                return conflict(
                        s.human()
                                ? "a finding you added is written by the next export, it needs no accept"
                                : "only a draft the agent did not write can be accepted, this finding is " + s.state());
            }
            if (pendingOf(finding, EditKind.ACCEPT).isPresent()) {
                return conflict("the draft is already accepted, pending export");
            }
            return record(history, EventOperation.EDIT_MADE, s, new EditPayload.Accept(strip(text)), by);
        });
    }

    @Override
    public EditOutcome voidFinding(FindingKey finding, String reason, String by) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        String r = reason.strip();
        HumanText.checkLine("the reason", r, REASON_MAX, problems);
        return inTx(spec(by, EventOperation.EDIT_MADE).reason(r), history -> {
            Optional<Subject> found = subject(finding);
            if (found.isEmpty()) {
                return notFound(finding);
            }
            Subject s = found.get();
            checkIds(s.pr(), problems, r);
            if (!problems.isEmpty()) {
                return invalid(problems);
            }
            if (!s.inFile()) {
                return conflict(
                        s.draft()
                                ? (s.human()
                                        ? "a finding you added and have not exported is removed by undoing the add"
                                        : "a draft is not in the review file, so there is nothing to void")
                                : "the finding is already " + s.state());
            }
            if (pendingOf(finding, EditKind.VOID).isPresent()) {
                return conflict("the finding is already voided, pending export");
            }
            return record(history, EventOperation.EDIT_MADE, s, new EditPayload.VoidFinding(r), by);
        });
    }

    @Override
    public EditOutcome changeSeverity(FindingKey finding, Severity to, String by) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        if (!problems.isEmpty()) {
            return invalid(problems);
        }
        return inTx(spec(by, EventOperation.EDIT_MADE), history -> {
            Optional<Subject> found = subject(finding);
            if (found.isEmpty()) {
                return notFound(finding);
            }
            Subject s = found.get();
            if (!s.inFile() && !s.draft()) {
                return conflict("the finding is " + s.state() + severityAfterReopen(s));
            }
            Optional<PendingEdit> earlier = pendingOf(finding, EditKind.SEVERITY);
            if (to == effectiveSeverity(s)) {
                return conflict("the finding is already a " + to.name().toLowerCase(Locale.ROOT));
            }
            if (to == s.severity()) {
                return conflict("that is the severity the finding has: undo the pending change instead");
            }
            earlier.ifPresent(e -> close(e.id(), "REPLACED", by));
            return record(
                    history,
                    earlier.isPresent() ? EventOperation.EDIT_REPLACED : EventOperation.EDIT_MADE,
                    s,
                    new EditPayload.SeverityChange(s.severity(), to),
                    by);
        });
    }

    @Override
    public EditOutcome editText(FindingKey finding, EditPayload.Text fields, String by) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        EditPayload.Text t = new EditPayload.Text(
                fields.title().map(String::strip),
                fields.where().map(String::strip),
                fields.what().map(String::strip),
                fields.failure().map(String::strip),
                fields.rule().map(String::strip),
                fields.anchors());
        t.title().ifPresent(v -> HumanText.checkLine("the title", v, TITLE_MAX, problems));
        t.where().ifPresent(v -> HumanText.checkField("Where", v, problems));
        t.what().ifPresent(v -> HumanText.checkField("What", v, problems));
        t.failure().ifPresent(v -> HumanText.checkField("Failure", v, problems));
        t.rule().ifPresent(v -> HumanText.checkField("Rule", v, problems));
        return inTx(spec(by, EventOperation.EDIT_MADE), history -> {
            Optional<Subject> found = subject(finding);
            if (found.isEmpty()) {
                return notFound(finding);
            }
            Subject s = found.get();
            checkIds(
                    s.pr(),
                    problems,
                    t.title().orElse(""),
                    t.where().orElse(""),
                    t.what().orElse(""),
                    t.failure().orElse(""),
                    t.rule().orElse(""));
            if (!problems.isEmpty()) {
                return invalid(problems);
            }
            if (!editable(s)) {
                return conflict("the finding is " + s.state());
            }
            Optional<PendingEdit> earlier = pendingOf(finding, t.kind());
            EditPayload.Text kept = t;
            if (earlier.isPresent()) {
                kept = t.over((EditPayload.Text) earlier.get().payload());
                close(earlier.get().id(), "REPLACED", by);
            }
            return record(
                    history,
                    earlier.isPresent() ? EventOperation.EDIT_REPLACED : EventOperation.EDIT_MADE,
                    s,
                    kept,
                    by);
        });
    }

    @Override
    public EditOutcome add(PrNumber pr, HumanFinding finding, String by) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        FindingText text = strip(finding.text());
        HumanText.checkText(text, problems);
        if (text.failure().isEmpty() && finding.severity() != Severity.NIT) {
            problems.add("R012: a finding outside Nitpicks needs a Failure");
        }
        // Git before the transaction: the lines must exist, and their hash is the anchor's
        HumanFinding.Location at = finding.location();
        Optional<String> quoted = git.blob(at.commit(), at.path()).flatMap(b -> quote(b, at.lines()));
        if (quoted.isEmpty()) {
            problems.add(at.path() + ":" + at.lines() + " does not exist at "
                    + at.commit().shortHex());
        }
        return inTx(spec(by, EventOperation.CREATED), history -> {
            checkIds(
                    pr,
                    problems,
                    text.title(),
                    text.where(),
                    text.what(),
                    text.failure().orElse(""),
                    text.rule());
            if (!problems.isEmpty() || quoted.isEmpty()) {
                return invalid(problems);
            }
            FindingKey key = FindingKey.of(ids.next());
            jdbc.sql("""
                            INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, introduced,
                                origin, status)
                            VALUES (?, ?, NULL, ?, ?, ?, ?, ?, ?)
                            """)
                    .param(key.value())
                    .param(pr.value())
                    .param(String.valueOf(finding.severity().letter()))
                    .param(finding.severity().name())
                    .param(text.title())
                    .param(finding.introduced().name())
                    .param(FindingOrigin.HUMAN.name())
                    .param(FindingStatus.DRAFT.name())
                    .update();
            Anchor anchor = new Anchor(
                    at.commit(),
                    at.path(),
                    at.side(),
                    at.lines(),
                    AnchorRows.sha256(quoted.get()),
                    AnchorRole.PRIMARY,
                    false);
            AnchorRows.replaceAnchors(jdbc, key, List.of(new AnchorRows.Stored(anchor, Optional.empty())));
            Subject s = new Subject(
                    key,
                    pr,
                    finding.severity(),
                    FindingOrigin.HUMAN.name(),
                    FindingStatus.DRAFT,
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty());
            return record(
                    history,
                    EventOperation.CREATED,
                    s,
                    new EditPayload.Add(new HumanFinding(finding.severity(), finding.introduced(), text, at)),
                    by);
        });
    }

    @Override
    public EditOutcome undo(EditId edit, String by) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        if (!problems.isEmpty()) {
            return invalid(problems);
        }
        return inTx(spec(by, EventOperation.EDIT_UNDONE), history -> undoIn(history, edit, by));
    }

    /** Undoes a pending edit in the caller's transaction and scope, as {@link #undo} does. */
    EditOutcome undoIn(EventScope history, EditId edit, String by) {
        {
            Optional<Stored> found = jdbc.sql("SELECT " + COLUMNS + ", state FROM pending_edit WHERE id = ?")
                    .param(edit.value())
                    .query((rs, row) -> new Stored(edit(rs), rs.getString("state")))
                    .optional();
            if (found.isEmpty()) {
                return new EditOutcome.Refused(Refusal.NOT_FOUND, "no edit " + edit);
            }
            Stored e = found.get();
            if (!e.state().equals("PENDING")) {
                return conflict("the edit is " + e.state().toLowerCase(Locale.ROOT) + ", not pending");
            }
            history.note(e.edit().finding(), EventOperation.EDIT_UNDONE, EventRefs.edit(edit));
            if (e.edit().kind() == EditKind.ADD) {
                // The finding exists only because of the add: it goes, with every pending edit of it
                for (PendingEdit other : pending(e.edit().finding())) {
                    close(other.id(), "UNDONE", by);
                }
                String key = e.edit().finding().value();
                jdbc.sql("DELETE FROM finding_anchor WHERE finding_key = ?")
                        .param(key)
                        .update();
                jdbc.sql("DELETE FROM finding_flow WHERE finding_key = ?")
                        .param(key)
                        .update();
                jdbc.sql("DELETE FROM finding WHERE key = ? AND origin = 'HUMAN' AND status = 'DRAFT'")
                        .param(key)
                        .update();
            } else {
                close(edit, "UNDONE", by);
                deleteIfNoOnesDraft(e.edit().finding());
            }
            return new EditOutcome.Recorded(e.edit());
        }
    }

    /**
     * A draft kept past its jobs' discards only for the user's edit (F16-1) goes once its last pending edit is undone:
     * no later discard would remove it (wave M3b review, N19-2). A draft a job still holds stays for that job.
     */
    private void deleteIfNoOnesDraft(FindingKey finding) {
        String orphan = """
                SELECT f.key FROM finding f
                WHERE f.key = ? AND f.origin = 'SUBMISSION' AND f.status = 'DRAFT'
                    AND EXISTS (SELECT 1 FROM finding_submission s WHERE s.finding_key = f.key)
                    AND NOT EXISTS (SELECT 1 FROM finding_submission s WHERE s.finding_key = f.key AND s.discarded = 0)
                    AND NOT EXISTS (SELECT 1 FROM pending_edit p WHERE p.finding_key = f.key AND p.state = 'PENDING')
                """;
        for (String table : List.of("finding_anchor", "finding_flow")) {
            jdbc.sql("DELETE FROM " + table + " WHERE finding_key IN (" + orphan + ")")
                    .param(finding.value())
                    .update();
        }
        jdbc.sql("DELETE FROM finding WHERE key IN (" + orphan + ")")
                .param(finding.value())
                .update();
    }

    private record Stored(PendingEdit edit, String state) {}

    // THR-2: proposals

    @Override
    public EditOutcome propose(
            FindingKey finding,
            EditPayload payload,
            String rationale,
            JobId job,
            Optional<String> message,
            Optional<CommitSha> head) {
        List<String> problems = new ArrayList<>();
        String why = CleanText.clean(rationale).strip();
        if (why.isBlank()) {
            problems.add("the rationale is blank: say why the finding should change");
        } else if (CleanText.length(why) > RATIONALE_MAX) {
            problems.add("the rationale has " + CleanText.length(why) + " characters, the most is " + RATIONALE_MAX);
        }
        Optional<ProposalKind> kind = Proposals.kind(payload);
        if (kind.isEmpty()) {
            return invalid(List.of("the agent proposes text, severity, evidence, an anchor, a void or a reopen, not "
                    + payload.kind().name().toLowerCase(Locale.ROOT)));
        }
        EditPayload p = Proposals.stripped(payload);
        Proposals.checkFields(p, problems);
        EventSpec spec = EventSpec.of(Actor.askJob(job), EventOperation.PROPOSAL_MADE)
                .head(head)
                .refs(EventRefs.job(job));
        return inTx(spec, history -> {
            Optional<Subject> found = subject(finding);
            if (found.isEmpty()) {
                return notFound(finding);
            }
            Subject s = found.get();
            checkIds(s.pr(), problems, Proposals.texts(p).toArray(String[]::new));
            List<ProposalKind> made = jdbc.sql("""
                            SELECT kind, payload_json FROM pending_edit
                            WHERE proposed_by_job = ? AND origin = 'AGENT_PROPOSAL' ORDER BY id
                            """)
                    .param(job.value())
                    .query((rs, row) -> Proposals.kind(EditJson.decode(
                                    EditKind.valueOf(rs.getString("kind")), rs.getString("payload_json")))
                            .orElseThrow())
                    .list();
            if (made.size() >= MAX_PROPOSALS_PER_JOB) {
                problems.add(
                        "this reply has " + MAX_PROPOSALS_PER_JOB + " proposals already, the most one reply may make");
            }
            if (made.contains(kind.get())) {
                problems.add("this reply has a " + kind.get().tool() + " proposal already, one of each kind");
            }
            EditPayload stored = p;
            switch (p) {
                case EditPayload.VoidFinding v -> {
                    if (!s.inFile()) {
                        problems.add("the finding is " + s.state() + ": only an open finding can be voided");
                    }
                }
                case EditPayload.Accept a -> {
                    Optional<FindingText> text = FileText.text(s.fileText().orElse(null));
                    if (!s.closed()) {
                        problems.add("the finding is " + s.state() + ": only a closed finding can be reopened");
                    } else if (text.isEmpty() || s.fileId().isEmpty()) {
                        problems.add("Skeptic kept no copy of this finding's text, so it cannot be reopened: say so in"
                                + " the reply, and the user can add it again");
                    } else {
                        stored = EditPayload.Accept.reopen(
                                text.get(), a.reopens().orElseThrow());
                    }
                }
                case EditPayload.SeverityChange c -> {
                    if (c.to() == effectiveSeverity(s)) {
                        problems.add("the finding is already a " + c.to().name().toLowerCase(Locale.ROOT));
                    }
                    stored = new EditPayload.SeverityChange(s.severity(), c.to());
                }
                case EditPayload.Text t -> {}
                case EditPayload.Add a -> {}
            }
            if (!problems.isEmpty()) {
                return invalid(problems);
            }
            Proposal.Basis basis = basis(s);
            PendingEdit edit = new PendingEdit(
                    EditId.of(ids.next()),
                    s.pr(),
                    s.key(),
                    stored,
                    AGENT,
                    clock.instant(),
                    EditOrigin.AGENT_PROPOSAL,
                    Optional.of(new PendingEdit.Proposed(job, message, why)));
            history.note(s.key(), EventOperation.PROPOSAL_MADE, EventRefs.edit(edit.id()));
            jdbc.sql("""
                            INSERT INTO pending_edit (id, pr_number, finding_key, kind, payload_json, created_by,
                                created_at, state, origin, proposed_by_job, message, rationale, basis_json)
                            VALUES (?, ?, ?, ?, ?, ?, ?, 'PROPOSED', 'AGENT_PROPOSAL', ?, ?, ?, ?)
                            """)
                    .param(edit.id().value())
                    .param(edit.pr().value())
                    .param(edit.finding().value())
                    .param(edit.kind().name())
                    .param(EditJson.encode(stored))
                    .param(AGENT)
                    .param(edit.createdAt().toString())
                    .param(job.value())
                    .param(message.orElse(null))
                    .param(why)
                    .param(encode(basis))
                    .update();
            return new EditOutcome.Recorded(edit);
        });
    }

    @Override
    public EditOutcome accept(EditId proposal, String by, boolean confirmStale, Optional<String> staleDigest) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        if (!problems.isEmpty()) {
            return invalid(problems);
        }
        return inTx(spec(by, EventOperation.PROPOSAL_ACCEPTED), history -> {
            Optional<Waiting> found = waiting(proposal);
            if (found.isEmpty()) {
                return new EditOutcome.Refused(Refusal.NOT_FOUND, "no edit " + proposal);
            }
            Waiting w = found.get();
            if (!w.state().equals(EditState.PROPOSED.name())) {
                return conflict("the edit is " + w.state().toLowerCase(Locale.ROOT) + ", not a proposal waiting");
            }
            PendingEdit edit = w.edit();
            Optional<Subject> subject = subject(edit.finding());
            if (subject.isEmpty()) {
                return notFound(edit.finding());
            }
            Subject s = subject.get();
            List<String> changed = changedSince(w.basis(), basis(s), edit.kind());
            boolean confirmed = confirmStale
                    && staleDigest
                            .map(d -> d.equals(PendingEdits.staleDigest(changed)))
                            .orElse(true);
            if (!changed.isEmpty() && !confirmed) {
                return new EditOutcome.Refused(
                        Refusal.CONFLICT,
                        changed.stream()
                                .map(c -> "the finding changed since the agent proposed this: " + c)
                                .toList(),
                        Optional.of(EditOutcome.PROPOSAL_STALE));
            }
            EditPayload payload = edit.payload();
            switch (payload) {
                case EditPayload.VoidFinding v -> {
                    if (!s.inFile()) {
                        return conflict("the finding is " + s.state());
                    }
                    if (pendingOf(s.key(), EditKind.VOID).isPresent()) {
                        return conflict("the finding is already voided, pending export");
                    }
                }
                case EditPayload.Accept a -> {
                    if (!s.closed()) {
                        return conflict("the finding is " + s.state() + ": only a closed finding can be reopened");
                    }
                    if (pendingOf(s.key(), EditKind.REOPEN).isPresent()) {
                        return conflict("the finding is already reopened, pending export");
                    }
                    Optional<EditOutcome> refused = reopenRefused(s);
                    if (refused.isPresent()) {
                        return refused.get();
                    }
                }
                case EditPayload.SeverityChange c -> {
                    if (!s.inFile() && !s.draft()) {
                        return conflict("the finding is " + s.state() + severityAfterReopen(s));
                    }
                    if (c.to() == effectiveSeverity(s)) {
                        return conflict(
                                "the finding is already a " + c.to().name().toLowerCase(Locale.ROOT));
                    }
                    if (c.to() == s.severity()) {
                        return conflict("that is the severity the finding has: undo the pending change instead");
                    }
                    payload = new EditPayload.SeverityChange(s.severity(), c.to());
                }
                case EditPayload.Text t -> {
                    if (!editable(s)) {
                        return conflict("the finding is " + s.state() + ": reopen it first");
                    }
                }
                case EditPayload.Add a -> {
                    return conflict("an add is not a proposal");
                }
            }
            Optional<PendingEdit> earlier = pendingOf(s.key(), edit.kind());
            if (earlier.isPresent() && payload instanceof EditPayload.Text t) {
                payload = t.over((EditPayload.Text) earlier.get().payload());
            }
            earlier.ifPresent(e -> close(e.id(), "REPLACED", by));
            String now = clock.instant().toString();
            jdbc.sql("""
                            UPDATE pending_edit SET state = 'PENDING', payload_json = ?, created_by = ?,
                                decided_by = ?, decided_at = ?
                            WHERE id = ? AND state = 'PROPOSED'
                            """)
                    .param(EditJson.encode(payload))
                    .param(by.strip())
                    .param(by.strip())
                    .param(now)
                    .param(proposal.value())
                    .update();
            history.note(s.key(), EventOperation.PROPOSAL_ACCEPTED, EventRefs.edit(proposal));
            return new EditOutcome.Recorded(new PendingEdit(
                    edit.id(),
                    edit.pr(),
                    edit.finding(),
                    payload,
                    by.strip(),
                    edit.createdAt(),
                    edit.origin(),
                    edit.proposal()));
        });
    }

    /**
     * Why a reopen of {@code s} under its own id cannot be accepted now: the linter refuses a closed id coming back
     * ({@link EditOutcome#REOPEN_NEEDS_NEW_ID}), or the probe has no answer yet. Empty when it can.
     */
    Optional<EditOutcome> reopenRefused(Subject s) {
        if (FileText.text(s.fileText().orElse(null)).isEmpty()) {
            return Optional.of(conflict("Skeptic kept no copy of this finding's text, so it cannot be reopened: add it"
                    + " again instead"));
        }
        LinterProbe.HumanPass sameId = reopen.sameId();
        return switch (sameId.support()) {
            case ACCEPTED -> Optional.empty();
            case REJECTED ->
                Optional.of(new EditOutcome.Refused(
                        Refusal.CONFLICT,
                        List.of("your linter does not accept " + s.fileId().orElse("the id")
                                + " coming back into the Findings section: add it again with a new id ("
                                + sameId.detail() + ")"),
                        Optional.of(EditOutcome.REOPEN_NEEDS_NEW_ID)));
            case UNKNOWN ->
                Optional.of(conflict("whether your linter accepts a reopened id is not known yet (" + sameId.detail()
                        + "), try again shortly"));
        };
    }

    @Override
    public EditOutcome reject(EditId proposal, String by, Optional<String> reason) {
        List<String> problems = new ArrayList<>();
        checkBy(by, problems);
        Optional<String> why = reason.map(CleanText::clean).map(String::strip).filter(r -> !r.isEmpty());
        why.filter(r -> CleanText.length(r) > RATIONALE_MAX)
                .ifPresent(r -> problems.add(
                        "the reason has " + CleanText.length(r) + " characters, the most is " + RATIONALE_MAX));
        if (!problems.isEmpty()) {
            return invalid(problems);
        }
        return inTx(spec(by, EventOperation.PROPOSAL_REJECTED), history -> {
            Optional<Waiting> found = waiting(proposal);
            if (found.isEmpty()) {
                return new EditOutcome.Refused(Refusal.NOT_FOUND, "no edit " + proposal);
            }
            Waiting w = found.get();
            if (!w.state().equals(EditState.PROPOSED.name())) {
                return conflict("the edit is " + w.state().toLowerCase(Locale.ROOT) + ", not a proposal waiting");
            }
            String now = clock.instant().toString();
            jdbc.sql("""
                            UPDATE pending_edit SET state = 'REJECTED', decided_by = ?, decided_at = ?,
                                reject_reason = ?, closed_by = ?, closed_at = ?
                            WHERE id = ? AND state = 'PROPOSED'
                            """)
                    .param(by.strip())
                    .param(now)
                    .param(why.orElse(null))
                    .param(by.strip())
                    .param(now)
                    .param(proposal.value())
                    .update();
            history.note(
                    w.edit().finding(), Optional.of(EventOperation.PROPOSAL_REJECTED), why, EventRefs.edit(proposal));
            return new EditOutcome.Recorded(w.edit());
        });
    }

    @Override
    public List<Proposal> proposals(PrNumber pr) {
        return proposals("pr_number = ?", pr.value());
    }

    @Override
    public List<Proposal> proposals(FindingKey finding) {
        return proposals("finding_key = ?", finding.value());
    }

    @Override
    public Optional<Proposal> proposal(EditId proposal) {
        return proposals("id = ? AND origin = 'AGENT_PROPOSAL'", proposal.value()).stream()
                .findFirst();
    }

    @Override
    public int lapseProposals(JobId job, String reason) {
        String why = CleanText.oneLine(reason);
        Integer lapsed = tx.execute(status -> ProposalLapses.ofJob(jdbc, events, job, why, ids));
        if (lapsed == null) {
            throw new IllegalStateException("the transaction returned nothing");
        }
        return lapsed;
    }

    private List<Proposal> proposals(String where, Object value) {
        List<Waiting> waiting = jdbc.sql("SELECT " + COLUMNS + ", state, basis_json FROM pending_edit WHERE " + where
                        + " AND state = 'PROPOSED' ORDER BY id")
                .param(value)
                .query((rs, row) -> waiting(rs))
                .list();
        Map<FindingKey, Optional<Proposal.Basis>> now = new HashMap<>();
        List<Proposal> out = new ArrayList<>();
        for (Waiting w : waiting) {
            Optional<Proposal.Basis> current =
                    now.computeIfAbsent(w.edit().finding(), k -> subject(k).map(this::basis));
            List<String> changed = current.map(
                            c -> changedSince(w.basis(), c, w.edit().kind()))
                    .orElse(List.of("the finding is gone"));
            out.add(new Proposal(w.edit(), Proposals.kind(w.edit().payload()).orElseThrow(), w.basis(), changed));
        }
        return out;
    }

    /** A proposal as stored, whatever its state now. */
    private record Waiting(PendingEdit edit, String state, Proposal.Basis basis) {}

    private Optional<Waiting> waiting(EditId id) {
        return jdbc.sql("SELECT " + COLUMNS
                        + ", state, basis_json FROM pending_edit WHERE id = ? AND origin = 'AGENT_PROPOSAL'")
                .param(id.value())
                .query((rs, row) -> waiting(rs))
                .optional();
    }

    private static Waiting waiting(ResultSet rs) throws SQLException {
        return new Waiting(edit(rs), rs.getString("state"), decode(rs.getString("basis_json")));
    }

    /**
     * The finding as a proposal is judged against: status, severity, its text's hash, its pending edits, its primary
     * anchor and, for a draft, its title (T2-5).
     */
    Proposal.Basis basis(Subject s) {
        Optional<String> primary = jdbc.sql("""
                        SELECT side, path, line_start, line_end, quoted_sha256 FROM finding_anchor
                        WHERE finding_key = ? AND role = ? ORDER BY position LIMIT 1
                        """)
                .param(s.key().value())
                .param(AnchorRole.PRIMARY.name())
                // Not the commit: an anchor carried to a new head on the same lines and text has not moved
                .query((rs, row) -> rs.getString("side") + " " + rs.getString("path") + ":" + rs.getInt("line_start")
                        + "-" + rs.getInt("line_end") + " " + rs.getString("quoted_sha256"))
                .optional();
        Optional<String> title = s.draft()
                ? jdbc.sql("SELECT title FROM finding WHERE key = ?")
                        .param(s.key().value())
                        .query(String.class)
                        .optional()
                : Optional.empty();
        return new Proposal.Basis(
                s.status(),
                s.severity(),
                s.blockSha256(),
                pending(s.key()).stream()
                        .map(e -> new Proposal.PendingRef(e.id(), e.kind()))
                        .toList(),
                primary,
                title);
    }

    /** {@link Proposals#encode} with the primary anchor and the draft's title (T2-5). */
    static String encode(Proposal.Basis basis) {
        ObjectNode root = (ObjectNode) JSON.readTree(Proposals.encode(basis));
        basis.primaryAnchor().ifPresent(a -> root.put("anchor", a));
        basis.draftTitle().ifPresent(t -> root.put("title", t));
        return JSON.writeValueAsString(root);
    }

    /** {@link Proposals#decode} with the primary anchor and the draft's title, empty in a basis stored before them. */
    static Proposal.Basis decode(@Nullable String json) {
        if (json == null) {
            throw new IllegalStateException("a proposal has no basis");
        }
        Proposal.Basis basis = Proposals.decode(json);
        JsonNode root = JSON.readTree(json);
        return new Proposal.Basis(
                basis.status(),
                basis.severity(),
                basis.blockSha256(),
                basis.pending(),
                text(root, "anchor"),
                text(root, "title"));
    }

    private static Optional<String> text(JsonNode root, String field) {
        JsonNode value = root.get(field);
        return value == null || value.isNull() ? Optional.empty() : Optional.of(value.asString());
    }

    /**
     * {@link Proposals#changedSince}, and a draft's title, and for a text or anchor proposal the primary anchor
     * (finding-threads §3.2: stale when the anchors it named moved). A basis stored before the anchor and the title
     * were kept has neither, and is not judged on them.
     */
    static List<String> changedSince(Proposal.Basis then, Proposal.Basis now, EditKind kind) {
        List<String> out = new ArrayList<>(Proposals.changedSince(then, now, kind));
        if (then.draftTitle().isPresent() && !then.draftTitle().equals(now.draftTitle())) {
            out.add("its title changed");
        }
        if ((kind == EditKind.TEXT || kind == EditKind.ANCHOR)
                && then.primaryAnchor().isPresent()
                && !then.primaryAnchor().equals(now.primaryAnchor())) {
            out.add("its primary anchor moved");
        }
        return out;
    }

    @Override
    public Optional<FindingText> storedText(FindingKey finding) {
        return FileText.json(jdbc, finding.value()).flatMap(FileText::text);
    }

    @Override
    public Optional<HumanFinding> reopenAsNew(FindingKey closed) {
        Optional<Subject> found = subject(closed);
        if (found.isEmpty() || !found.get().closed() || found.get().fileId().isEmpty()) {
            return Optional.empty();
        }
        Subject s = found.get();
        Optional<FindingText> text = FileText.text(s.fileText().orElse(null));
        Optional<HumanFinding.Location> at = jdbc.sql("""
                        SELECT commit_sha, path, side, line_start, line_end FROM finding_anchor
                        WHERE finding_key = ? AND role = 'PRIMARY' ORDER BY position LIMIT 1
                        """)
                .param(closed.value())
                .query((rs, row) -> new HumanFinding.Location(
                        CommitSha.of(rs.getString("commit_sha")),
                        RepoPath.of(rs.getString("path")),
                        Side.valueOf(rs.getString("side")),
                        LineRange.of(rs.getInt("line_start"), rs.getInt("line_end"))))
                .optional();
        if (text.isEmpty() || at.isEmpty()) {
            return Optional.empty();
        }
        FindingText t = text.get();
        String what = "Reopens " + s.fileId().get() + ". " + t.what();
        if (CleanText.length(what) > FIELD_MAX) {
            what = what.substring(0, what.offsetByCodePoints(0, FIELD_MAX));
        }
        Introduced introduced = jdbc.sql("SELECT introduced FROM finding WHERE key = ?")
                .param(closed.value())
                .query((rs, row) -> Optional.ofNullable(rs.getString(1))
                        .map(Introduced::valueOf)
                        .orElse(Introduced.INTRODUCED))
                .single();
        return Optional.of(new HumanFinding(
                s.severity(),
                introduced,
                new FindingText(t.title(), t.where(), what, t.failure(), t.rule()),
                at.get()));
    }

    @Override
    public List<PendingEdit> pending(PrNumber pr) {
        return jdbc.sql("SELECT " + COLUMNS
                        + " FROM pending_edit WHERE pr_number = ? AND state = 'PENDING' ORDER BY id")
                .param(pr.value())
                .query((rs, row) -> edit(rs))
                .list();
    }

    @Override
    public List<PendingEdit> pending(FindingKey finding) {
        return jdbc.sql("SELECT " + COLUMNS
                        + " FROM pending_edit WHERE finding_key = ? AND state = 'PENDING' ORDER BY id")
                .param(finding.value())
                .query((rs, row) -> edit(rs))
                .list();
    }

    private static final String CLOSED_COLUMNS =
            COLUMNS + ", state, closed_by, closed_at, exported_by_job, closed_reason, reject_reason";

    @Override
    public List<ClosedEdit> closed(PrNumber pr) {
        return jdbc.sql("SELECT " + CLOSED_COLUMNS
                        + " FROM pending_edit WHERE pr_number = ? AND state NOT IN ('PENDING', 'PROPOSED')"
                        + " ORDER BY closed_at DESC, id DESC")
                .param(pr.value())
                .query((rs, row) -> closedEdit(rs))
                .list();
    }

    @Override
    public List<ClosedEdit> closed(FindingKey finding) {
        return jdbc.sql("SELECT " + CLOSED_COLUMNS
                        + " FROM pending_edit WHERE finding_key = ? AND state NOT IN ('PENDING', 'PROPOSED')"
                        + " ORDER BY closed_at DESC, id DESC")
                .param(finding.value())
                .query((rs, row) -> closedEdit(rs))
                .list();
    }

    private static ClosedEdit closedEdit(ResultSet rs) throws SQLException {
        return new ClosedEdit(
                edit(rs),
                EditState.valueOf(rs.getString("state")),
                Optional.ofNullable(rs.getString("closed_by")).orElse(""),
                Optional.ofNullable(rs.getString("closed_at"))
                        .map(Instant::parse)
                        .orElse(Instant.EPOCH),
                Optional.ofNullable(rs.getString("exported_by_job")).map(JobId::of),
                Optional.ofNullable(rs.getString("closed_reason")),
                Optional.ofNullable(rs.getString("reject_reason")));
    }

    static PendingEdit edit(ResultSet rs) throws SQLException {
        EditKind kind = EditKind.valueOf(rs.getString("kind"));
        EditOrigin origin = EditOrigin.valueOf(rs.getString("origin"));
        Optional<PendingEdit.Proposed> proposed = origin == EditOrigin.AGENT_PROPOSAL
                ? Optional.of(new PendingEdit.Proposed(
                        JobId.of(rs.getString("proposed_by_job")),
                        Optional.ofNullable(rs.getString("message")),
                        Optional.ofNullable(rs.getString("rationale")).orElse("")))
                : Optional.empty();
        return new PendingEdit(
                EditId.of(rs.getString("id")),
                PrNumber.of(rs.getInt("pr_number")),
                FindingKey.of(rs.getString("finding_key")),
                EditJson.decode(kind, rs.getString("payload_json")),
                rs.getString("created_by"),
                Instant.parse(rs.getString("created_at")),
                origin,
                proposed);
    }

    private EditOutcome record(
            EventScope history, EventOperation operation, Subject s, EditPayload payload, String by) {
        return record(history, operation, s, payload, by, EditOrigin.USER);
    }

    /** Stores a pending edit of {@code s}, made by {@code by}, and says so in the scope's event. */
    EditOutcome record(
            EventScope history,
            EventOperation operation,
            Subject s,
            EditPayload payload,
            String by,
            EditOrigin origin) {
        PendingEdit edit = new PendingEdit(
                EditId.of(ids.next()), s.pr(), s.key(), payload, by.strip(), clock.instant(), origin, Optional.empty());
        history.note(s.key(), operation, EventRefs.edit(edit.id()));
        jdbc.sql("""
                        INSERT INTO pending_edit (id, pr_number, finding_key, kind, payload_json, created_by,
                            created_at, state, origin)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
                        """)
                .param(edit.id().value())
                .param(edit.pr().value())
                .param(edit.finding().value())
                .param(edit.kind().name())
                .param(EditJson.encode(payload))
                .param(edit.by())
                .param(edit.createdAt().toString())
                .param(origin.name())
                .update();
        return new EditOutcome.Recorded(edit);
    }

    void close(EditId edit, String state, String by) {
        jdbc.sql("UPDATE pending_edit SET state = ?, closed_by = ?, closed_at = ? WHERE id = ? AND state = 'PENDING'")
                .param(state)
                .param(by.strip())
                .param(clock.instant().toString())
                .param(edit.value())
                .update();
    }

    Optional<Subject> subject(FindingKey key) {
        return jdbc.sql("""
                        SELECT pr_number, current_severity, origin, status, file_id, file_block_hash, file_text_json
                        FROM finding WHERE key = ?
                        """)
                .param(key.value())
                .query((rs, row) -> new Subject(
                        key,
                        PrNumber.of(rs.getInt("pr_number")),
                        Severity.valueOf(rs.getString("current_severity")),
                        rs.getString("origin"),
                        FindingStatus.valueOf(rs.getString("status")),
                        Optional.ofNullable(rs.getString("file_id")),
                        Optional.ofNullable(rs.getString("file_block_hash")),
                        Optional.ofNullable(rs.getString("file_text_json"))))
                .optional();
    }

    /**
     * What a closed finding with a reopen pending needs before its severity changes: the export writes it back in the
     * section of the severity it had, and the next export can record a change from there.
     */
    private String severityAfterReopen(Subject s) {
        return s.closed() && pendingOf(s.key(), EditKind.REOPEN).isPresent()
                ? ": change its severity once its reopen is exported"
                : "";
    }

    /**
     * Whether the finding takes a text or anchor edit: in the review file, a draft, or closed with a reopen pending,
     * which writes it back with them. A severity edit needs it in the file or a draft.
     */
    boolean editable(Subject s) {
        return s.inFile()
                || s.draft()
                || (s.closed() && pendingOf(s.key(), EditKind.REOPEN).isPresent());
    }

    /** The severity the finding will have once its pending severity change is exported. */
    Severity effectiveSeverity(Subject s) {
        return pendingOf(s.key(), EditKind.SEVERITY)
                .map(e -> ((EditPayload.SeverityChange) e.payload()).to())
                .orElse(s.severity());
    }

    Optional<PendingEdit> pendingOf(FindingKey finding, EditKind kind) {
        return pending(finding).stream().filter(e -> e.kind() == kind).reduce((a, b) -> b);
    }

    void checkIds(PrNumber pr, List<String> problems, String... texts) {
        String all = String.join("\n", texts);
        if (!HumanText.hasIds(all)) {
            return;
        }
        Set<String> known =
                // A draft's id is in no review file, and the export can't log it (wave M2b review, E-3)
                new HashSet<>(
                        jdbc.sql("""
                                SELECT file_id FROM finding
                                WHERE pr_number = ? AND file_id IS NOT NULL AND status <> 'DRAFT'
                                """).param(pr.value()).query(String.class).list());
        HumanText.checkIds(pr, all, known, problems);
    }

    private static FindingText strip(FindingText t) {
        return new FindingText(
                t.title().strip(),
                t.where().strip(),
                t.what().strip(),
                t.failure().map(String::strip),
                t.rule().strip());
    }

    private static void checkBy(String by, List<String> problems) {
        if (by.isBlank()) {
            problems.add("who made the edit is blank");
        }
    }

    private static EditOutcome invalid(List<String> problems) {
        return new EditOutcome.Refused(Refusal.INVALID, problems);
    }

    private static EditOutcome notFound(FindingKey key) {
        return new EditOutcome.Refused(Refusal.NOT_FOUND, "no finding " + key);
    }

    private static EditOutcome conflict(String reason) {
        return new EditOutcome.Refused(Refusal.CONFLICT, reason);
    }

    /** The scope of one edit: the user's, or Skeptic's when no one is named (refused all the same). */
    private static EventSpec spec(String by, EventOperation operation) {
        return EventSpec.of(by.isBlank() ? Actor.system() : Actor.user(by), operation);
    }

    /** Runs the edit in one transaction and one history scope. A refusal rolls both back. */
    EditOutcome inTx(EventSpec spec, Function<EventScope, EditOutcome> work) {
        EditOutcome outcome = tx.execute(status -> {
            EditOutcome o = events.within(spec, work);
            if (o instanceof EditOutcome.Refused) {
                status.setRollbackOnly();
            }
            return o;
        });
        if (outcome == null) {
            throw new IllegalStateException("the transaction returned nothing");
        }
        return outcome;
    }

    /**
     * The lines of {@code range} joined with {@code \n}, as anchors quote them. A final newline ends the last line
     * rather than starting an empty one. Empty when the range runs past the end.
     */
    static Optional<String> quote(byte[] blob, LineRange range) {
        String content = new String(blob, StandardCharsets.UTF_8);
        List<String> lines = content.isEmpty() ? List.of() : List.of(content.split("\n", -1));
        if (content.endsWith("\n")) {
            lines = lines.subList(0, lines.size() - 1);
        }
        if (range.end() > lines.size()) {
            return Optional.empty();
        }
        return Optional.of(String.join("\n", lines.subList(range.start() - 1, range.end())));
    }
}
