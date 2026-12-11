package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditOutcome.Refusal;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.internal.events.EventScope;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pending edits in the {@code pending_edit} table (V5). A check that reads git (the lines of an added finding) runs
 * before the transaction, as the submission sink's do (F5-2). Every check of the finding's state runs inside the
 * transaction that writes the edit, so two edits of one finding can't both pass a check only one may.
 */
public final class SqlitePendingEdits implements PendingEdits {
    private static final String COLUMNS = "id, pr_number, finding_key, kind, payload_json, created_by, created_at";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final GitObjects git;
    private final UlidGenerator ids;
    private final Clock clock;
    private final EventScopes events;

    public SqlitePendingEdits(JdbcClient jdbc, TransactionTemplate tx, GitObjects git, UlidGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.git = git;
        this.ids = ids;
        this.clock = clock;
        this.events = new EventScopes(jdbc, ids);
    }

    /** The state of the finding an edit is for, as the checks need it. */
    private record Subject(FindingKey key, PrNumber pr, Severity severity, String origin, FindingStatus status) {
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
                return conflict("the finding is " + s.state());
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
                fields.rule().map(String::strip));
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
            if (!s.inFile() && !s.draft()) {
                return conflict("the finding is " + s.state());
            }
            Optional<PendingEdit> earlier = pendingOf(finding, EditKind.TEXT);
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
            Subject s = new Subject(key, pr, finding.severity(), FindingOrigin.HUMAN.name(), FindingStatus.DRAFT);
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
        return inTx(spec(by, EventOperation.EDIT_UNDONE), history -> {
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
        });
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
            COLUMNS + ", state, closed_by, closed_at, exported_by_job, closed_reason";

    @Override
    public List<ClosedEdit> closed(PrNumber pr) {
        return jdbc.sql("SELECT " + CLOSED_COLUMNS
                        + " FROM pending_edit WHERE pr_number = ? AND state <> 'PENDING'"
                        + " ORDER BY closed_at DESC, id DESC")
                .param(pr.value())
                .query((rs, row) -> closedEdit(rs))
                .list();
    }

    @Override
    public List<ClosedEdit> closed(FindingKey finding) {
        return jdbc.sql("SELECT " + CLOSED_COLUMNS
                        + " FROM pending_edit WHERE finding_key = ? AND state <> 'PENDING'"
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
                Optional.ofNullable(rs.getString("closed_reason")));
    }

    private static PendingEdit edit(ResultSet rs) throws SQLException {
        EditKind kind = EditKind.valueOf(rs.getString("kind"));
        return new PendingEdit(
                EditId.of(rs.getString("id")),
                PrNumber.of(rs.getInt("pr_number")),
                FindingKey.of(rs.getString("finding_key")),
                EditJson.decode(kind, rs.getString("payload_json")),
                rs.getString("created_by"),
                Instant.parse(rs.getString("created_at")));
    }

    private EditOutcome record(
            EventScope history, EventOperation operation, Subject s, EditPayload payload, String by) {
        PendingEdit edit =
                new PendingEdit(EditId.of(ids.next()), s.pr(), s.key(), payload, by.strip(), clock.instant());
        history.note(s.key(), operation, EventRefs.edit(edit.id()));
        jdbc.sql("""
                        INSERT INTO pending_edit (id, pr_number, finding_key, kind, payload_json, created_by,
                            created_at, state)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')
                        """)
                .param(edit.id().value())
                .param(edit.pr().value())
                .param(edit.finding().value())
                .param(edit.kind().name())
                .param(EditJson.encode(payload))
                .param(edit.by())
                .param(edit.createdAt().toString())
                .update();
        return new EditOutcome.Recorded(edit);
    }

    private void close(EditId edit, String state, String by) {
        jdbc.sql("UPDATE pending_edit SET state = ?, closed_by = ?, closed_at = ? WHERE id = ? AND state = 'PENDING'")
                .param(state)
                .param(by.strip())
                .param(clock.instant().toString())
                .param(edit.value())
                .update();
    }

    private Optional<Subject> subject(FindingKey key) {
        return jdbc.sql("SELECT pr_number, current_severity, origin, status FROM finding WHERE key = ?")
                .param(key.value())
                .query((rs, row) -> new Subject(
                        key,
                        PrNumber.of(rs.getInt("pr_number")),
                        Severity.valueOf(rs.getString("current_severity")),
                        rs.getString("origin"),
                        FindingStatus.valueOf(rs.getString("status"))))
                .optional();
    }

    /** The severity the finding will have once its pending severity change is exported. */
    private Severity effectiveSeverity(Subject s) {
        return pendingOf(s.key(), EditKind.SEVERITY)
                .map(e -> ((EditPayload.SeverityChange) e.payload()).to())
                .orElse(s.severity());
    }

    private Optional<PendingEdit> pendingOf(FindingKey finding, EditKind kind) {
        return pending(finding).stream().filter(e -> e.kind() == kind).reduce((a, b) -> b);
    }

    private void checkIds(PrNumber pr, List<String> problems, String... texts) {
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
    private EditOutcome inTx(EventSpec spec, Function<EventScope, EditOutcome> work) {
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
