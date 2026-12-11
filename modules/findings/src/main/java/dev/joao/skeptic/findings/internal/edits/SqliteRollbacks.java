package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.internal.FileText;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import dev.joao.skeptic.findings.internal.events.SnapshotJson;
import dev.joao.skeptic.findings.rollback.RollbackOutcome;
import dev.joao.skeptic.findings.rollback.RollbackPlan;
import dev.joao.skeptic.findings.rollback.Rollbacks;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** See {@link Rollbacks}. Plans from the event log and the store, applies through {@link SqlitePendingEdits}. */
public final class SqliteRollbacks implements Rollbacks {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final SqlitePendingEdits edits;
    private final ReopenProbe reopen;
    private final EventScopes events;

    public SqliteRollbacks(
            JdbcClient jdbc, TransactionTemplate tx, SqlitePendingEdits edits, UlidGenerator ids, ReopenProbe reopen) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.edits = edits;
        this.reopen = reopen;
        this.events = new EventScopes(jdbc, ids);
    }

    /**
     * A finding's state as the user sees it: the store's, with its pending edits applied.
     *
     * @param what empty when not known: a finding never in the review file's Findings section, an old snapshot
     */
    private record State(
            FindingStatus status,
            Severity severity,
            String title,
            Optional<String> where,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule,
            Optional<FindingSnapshot.SnapshotAnchor> anchor,
            List<FindingSnapshot.SnapshotAnchor> related) {

        State with(EditPayload payload) {
            return switch (payload) {
                case EditPayload.SeverityChange s ->
                    new State(status, s.to(), title, where, what, failure, rule, anchor, related);
                case EditPayload.VoidFinding v ->
                    new State(FindingStatus.VOIDED, severity, title, where, what, failure, rule, anchor, related);
                case EditPayload.Accept a
                when a.reopens().isPresent() ->
                    new State(FindingStatus.OPEN, severity, title, where, what, failure, rule, anchor, related);
                case EditPayload.Text t ->
                    new State(
                            status,
                            severity,
                            t.title().orElse(title),
                            t.where().or(() -> where),
                            t.what().or(() -> what),
                            t.failure().or(() -> failure),
                            t.rule().or(() -> rule),
                            t.primary().map(SqliteRollbacks::snapshot).or(() -> anchor),
                            related);
                default -> this;
            };
        }

        State withAnchor(Optional<FindingSnapshot.SnapshotAnchor> to) {
            return new State(status, severity, title, where, what, failure, rule, to, related);
        }
    }

    @Override
    public Optional<RollbackPlan> plan(FindingKey finding, String toEvent) {
        return target(finding, toEvent).flatMap(after -> plan(finding, toEvent, after));
    }

    /** The {@code after} of the finding's event, empty when it has no such event or the event left no finding. */
    private Optional<FindingSnapshot> target(FindingKey finding, String toEvent) {
        return jdbc.sql("SELECT after_json FROM finding_event WHERE id = ? AND finding_key = ?")
                .param(toEvent)
                .param(finding.value())
                .query((rs, row) -> Optional.ofNullable(rs.getString(1)))
                .optional()
                .flatMap(o -> o)
                .map(SnapshotJson::decode);
    }

    private Optional<RollbackPlan> plan(FindingKey finding, String toEvent, FindingSnapshot then) {
        Optional<SqlitePendingEdits.Subject> found = edits.subject(finding);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SqlitePendingEdits.Subject s = found.get();
        List<RollbackPlan.Step> steps = new ArrayList<>();
        List<String> approximations = new ArrayList<>();

        // A pending edit made since the event is undone, not inverted
        Set<EditId> pendingThen = new HashSet<>(then.pendingEdits().orElse(List.of()));
        if (then.pendingEdits().isEmpty()) {
            approximations.add(
                    "the event is from before history kept the pending edits, so none are taken as" + " pending then");
        }
        List<PendingEdit> pendingNow = edits.pending(finding);
        State target = state(then);
        // §5.1: the anchor then, re-mapped to the head as the re-reviews since carried it (THR review T2-4)
        Optional<FindingSnapshot.SnapshotAnchor> carried = carried(finding, toEvent, then.anchor());
        target = target.withAnchor(carried);
        for (EditId id : then.pendingEdits().orElse(List.of())) {
            Optional<EditPayload> payload = payload(id);
            if (payload.isPresent()) {
                target = target.with(payload.get());
            }
        }
        State asItIs = current(s);
        for (PendingEdit e : pendingNow) {
            asItIs = asItIs.with(e.payload());
        }
        if (same(target, asItIs)) {
            // Already as the event left it, by whichever edits: a rollback applied, say
            return Optional.of(plan(finding, toEvent, List.of(), List.of()));
        }
        List<PendingEdit> kept = new ArrayList<>();
        for (PendingEdit e : pendingNow) {
            if (pendingThen.contains(e.id())) {
                kept.add(e);
            } else {
                steps.add(new RollbackPlan.Step.Undo(e.id(), e.kind()));
            }
        }
        if (steps.stream().anyMatch(st -> st.kind() == EditKind.ADD)) {
            // Undoing the add removes the finding the user added, which is all there is to do
            return Optional.of(plan(finding, toEvent, steps, approximations));
        }

        State current = current(s);
        for (PendingEdit e : kept) {
            current = current.with(e.payload());
        }

        boolean closedThen = ProposalLapses.closed(target.status());
        boolean closedNow = ProposalLapses.closed(current.status());
        String event = "the state of event " + toEvent;
        if (closedThen && !closedNow) {
            if (current.status() == FindingStatus.DRAFT) {
                approximations.add("the finding is a draft, which a human pass cannot void");
            } else {
                steps.add(new RollbackPlan.Step.Create(new EditPayload.VoidFinding(
                        "Reverted to " + event + ", when it was " + word(target.status()))));
                if (target.status() != FindingStatus.VOIDED) {
                    approximations.add("it was " + word(target.status()) + " then: a human pass can only void it, so"
                            + " it is voided");
                }
            }
            return Optional.of(plan(finding, toEvent, steps, approximations));
        }
        if (closedThen) {
            // Closed then and now: nothing a human pass can change matters
            return Optional.of(plan(finding, toEvent, steps, approximations));
        }
        if (closedNow) {
            Optional<FindingText> text = FileText.text(s.fileText().orElse(null));
            LinterProbe.HumanPass sameId = reopen.sameId();
            if (text.isEmpty() || s.fileId().isEmpty()) {
                approximations.add(
                        "Skeptic kept no copy of the finding's text, so it cannot be reopened: add it" + " again");
                return Optional.of(plan(finding, toEvent, steps, approximations));
            }
            if (!sameId.accepted()) {
                approximations.add("your linter does not accept " + s.fileId().get() + " coming back into the"
                        + " Findings section, so it cannot be reopened under its id: add it again with a new id ("
                        + sameId.detail() + ")");
                return Optional.of(plan(finding, toEvent, steps, approximations));
            }
            EditPayload.Accept reopenStep = EditPayload.Accept.reopen(text.get(), "Reverted to " + event);
            List<String> wrong = checks(s, reopenStep);
            if (!wrong.isEmpty()) {
                approximations.add("the text Skeptic kept of " + s.fileId().get() + " cannot be written back as it"
                        + " is (" + String.join(", ", wrong) + "), so it cannot be reopened: add it again");
                return Optional.of(plan(finding, toEvent, steps, approximations));
            }
            steps.add(new RollbackPlan.Step.Create(reopenStep));
            if (FileText.block(s.fileText().orElse(null)).isEmpty()) {
                approximations.add(
                        "Skeptic kept only the fields of " + s.fileId().get() + ", not its block as the"
                                + " review file had it, so it comes back without its formatting, code blocks and continuation"
                                + " lines");
            }
        }

        if (target.severity() != current.severity()) {
            steps.add(new RollbackPlan.Step.Create(new EditPayload.SeverityChange(s.severity(), target.severity())));
        }
        Optional<String> title = changed(Optional.of(target.title()), Optional.of(current.title()));
        Optional<String> what = changed(target.what(), current.what());
        Optional<String> failure = changed(target.failure(), current.failure());
        Optional<String> rule = changed(target.rule(), current.rule());
        boolean anchorMoved = target.anchor().isPresent() && !sameAnchor(target.anchor(), current.anchor());
        Optional<String> where = changed(target.where(), current.where());
        if (then.truncated()
                && (title.isPresent()
                        || what.isPresent()
                        || failure.isPresent()
                        || rule.isPresent()
                        || where.isPresent())) {
            // Text cut to fit the history is never written back: it would replace the whole with a part (T1-2)
            approximations.add(
                    "the text then was cut to fit the history, so the title and fields are left as they" + " are");
            title = Optional.empty();
            what = Optional.empty();
            failure = Optional.empty();
            rule = Optional.empty();
            where = Optional.empty();
        }
        title = checked(
                s, "the title", title, v -> text(Optional.of(v), none(), none(), none(), none()), approximations);
        where = checked(s, "Where", where, v -> text(none(), Optional.of(v), none(), none(), none()), approximations);
        what = checked(s, "What", what, v -> text(none(), none(), Optional.of(v), none(), none()), approximations);
        failure = checked(
                s, "Failure", failure, v -> text(none(), none(), none(), Optional.of(v), none()), approximations);
        rule = checked(s, "Rule", rule, v -> text(none(), none(), none(), none(), Optional.of(v)), approximations);
        Optional<CommitSha> head = current.anchor().map(FindingSnapshot.SnapshotAnchor::commit);
        if (anchorMoved
                && carried.isPresent()
                && head.isPresent()
                && !carried.get().commit().equals(head.get())) {
            // A re-review moved the finding to a new head since, and the anchor then is not on the way it carried
            approximations.add("the anchor then is at " + carried.get().commit().shortHex() + " and could not be"
                    + " re-mapped to the head, so it is left where it is");
            anchorMoved = false;
        }
        Optional<Anchor> restored = Optional.empty();
        if (anchorMoved) {
            restored = target.anchor().flatMap(SqliteRollbacks::anchor);
            if (restored.isEmpty()) {
                approximations.add("the anchor then is not known in full, so only its Where is restored");
            } else if (target.where().isEmpty()) {
                approximations.add("the Where then is not known, so the anchor is not restored");
                restored = Optional.empty();
            }
        }
        if (restored.isPresent()) {
            EditPayload.Text move = EditPayload.Text.reanchor(target.where().orElseThrow(), restored.get());
            List<String> wrong = checks(s, move);
            if (wrong.isEmpty()) {
                steps.add(new RollbackPlan.Step.Create(move));
            } else {
                approximations.add("the Where then cannot be written back as it is (" + String.join(", ", wrong)
                        + "), so the anchor is left where it is");
            }
            where = Optional.empty();
        }
        if (title.isPresent() || where.isPresent() || what.isPresent() || failure.isPresent() || rule.isPresent()) {
            steps.add(new RollbackPlan.Step.Create(new EditPayload.Text(title, where, what, failure, rule)));
            // The history keeps a field's words, the view's, not its Markdown (T2-2)
            approximations.add("the old text is written back as words, without the Markdown formatting and"
                    + " continuation lines it may have had");
        }
        if (target.what().isEmpty() && current.what().isPresent()) {
            approximations.add("What, Failure and Rule then are not known, so they are left as they are");
        }
        if (!sameRelated(target.related(), current.related()) && !then.related().isEmpty()) {
            approximations.add("the related anchors then differ from now, and a human pass cannot set them, so they"
                    + " are left as they are");
        }
        return Optional.of(plan(finding, toEvent, steps, approximations));
    }

    private static RollbackPlan plan(
            FindingKey finding, String to, List<RollbackPlan.Step> steps, List<String> approximations) {
        StringBuilder canonical = new StringBuilder(to).append('\n');
        for (RollbackPlan.Step step : steps) {
            switch (step) {
                case RollbackPlan.Step.Undo u -> canonical.append("UNDO ").append(u.edit());
                case RollbackPlan.Step.Create c ->
                    canonical.append("CREATE ").append(c.kind()).append(' ').append(EditJson.encode(c.payload()));
            }
            canonical.append('\n');
        }
        approximations.forEach(a -> canonical.append("~ ").append(a).append('\n'));
        return new RollbackPlan(finding, to, steps, approximations, sha256(canonical.toString()));
    }

    @Override
    public RollbackOutcome apply(FindingKey finding, String toEvent, String planSha256, String by) {
        if (by.isBlank()) {
            return new RollbackOutcome.Refused(
                    EditOutcome.Refusal.INVALID, List.of("who asked for the rollback is blank"), Optional.empty());
        }
        EventSpec spec = EventSpec.of(Actor.user(by), EventOperation.ROLLBACK_REQUESTED)
                .refs(EventRefs.none().withRollbackOf(toEvent));
        RollbackOutcome outcome = tx.execute(status -> {
            Optional<RollbackPlan> plan = plan(finding, toEvent);
            if (plan.isEmpty()) {
                return new RollbackOutcome.Refused(
                        EditOutcome.Refusal.NOT_FOUND,
                        List.of("finding " + finding + " has no event " + toEvent + " to revert to"),
                        Optional.empty());
            }
            if (!plan.get().planSha256().equals(planSha256)) {
                return new RollbackOutcome.Refused(
                        EditOutcome.Refusal.CONFLICT,
                        List.of("the finding changed since the plan was shown: look at the new plan"),
                        Optional.of(ROLLBACK_PLAN_CHANGED));
            }
            if (plan.get().empty()) {
                return new RollbackOutcome.Applied(Optional.empty(), List.of(), List.of());
            }
            String newest = newestEvent(finding).orElse("");
            RollbackOutcome applied = events.within(spec, scope -> {
                List<PendingEdit> created = new ArrayList<>();
                List<EditId> undone = new ArrayList<>();
                for (RollbackPlan.Step step : plan.get().steps()) {
                    EditOutcome done = switch (step) {
                        case RollbackPlan.Step.Undo u -> edits.undoIn(scope, u.edit(), by);
                        case RollbackPlan.Step.Create c -> create(scope, finding, c.payload(), by);
                    };
                    if (done instanceof EditOutcome.Refused r) {
                        return new RollbackOutcome.Refused(r.refusal(), r.reasons(), r.code());
                    }
                    EditOutcome.Recorded recorded = (EditOutcome.Recorded) done;
                    if (step instanceof RollbackPlan.Step.Undo) {
                        undone.add(recorded.edit().id());
                    } else {
                        created.add(recorded.edit());
                    }
                }
                scope.note(
                        finding,
                        EventOperation.ROLLBACK_REQUESTED,
                        EventRefs.none().withRollbackOf(toEvent));
                return new RollbackOutcome.Applied(Optional.empty(), created, undone);
            });
            if (applied instanceof RollbackOutcome.Refused) {
                status.setRollbackOnly();
                return applied;
            }
            RollbackOutcome.Applied a = (RollbackOutcome.Applied) applied;
            return new RollbackOutcome.Applied(
                    newestEvent(finding).filter(id -> !id.equals(newest)), a.created(), a.undone());
        });
        if (outcome == null) {
            throw new IllegalStateException("the transaction returned nothing");
        }
        return outcome;
    }

    /** Creates one inverse edit as the user's, replacing their pending edit of its kind. */
    private EditOutcome create(
            dev.joao.skeptic.findings.internal.events.EventScope scope,
            FindingKey finding,
            EditPayload payload,
            String by) {
        Optional<SqlitePendingEdits.Subject> s = edits.subject(finding);
        if (s.isEmpty()) {
            return new EditOutcome.Refused(EditOutcome.Refusal.NOT_FOUND, "no finding " + finding);
        }
        Optional<PendingEdit> earlier = edits.pendingOf(finding, payload.kind());
        EditPayload p = payload;
        if (earlier.isPresent() && payload instanceof EditPayload.Text t) {
            p = t.over((EditPayload.Text) earlier.get().payload());
        }
        // Checked as the user's own edit of the kind would be, before anything is closed (T2-3, X-2)
        List<String> wrong = checks(s.get(), p);
        if (!wrong.isEmpty()) {
            return new EditOutcome.Refused(EditOutcome.Refusal.INVALID, wrong);
        }
        earlier.ifPresent(e -> edits.close(e.id(), "REPLACED", by));
        return HumanTextInverse.record(
                edits, scope, EventOperation.ROLLBACK_REQUESTED, s.get(), p, by, EditOrigin.ROLLBACK);
    }

    /** What the user's own edit of the payload's kind would refuse in it. */
    private List<String> checks(SqlitePendingEdits.Subject s, EditPayload payload) {
        return HumanTextInverse.check(s.pr(), payload, knownIds(s));
    }

    /** The ids of the PR's findings that are in a review file, which an edit's text may name. */
    private java.util.Set<String> knownIds(SqlitePendingEdits.Subject s) {
        return new HashSet<>(
                jdbc.sql("""
                        SELECT file_id FROM finding
                        WHERE pr_number = ? AND file_id IS NOT NULL AND status <> 'DRAFT'
                        """).param(s.pr().value()).query(String.class).list());
    }

    /**
     * The value to restore, when it passes the checks of the user's own edit. One that does not is left as it is, and
     * the plan says so (T2-3).
     */
    private Optional<String> checked(
            SqlitePendingEdits.Subject s,
            String name,
            Optional<String> value,
            java.util.function.Function<String, EditPayload.Text> as,
            List<String> approximations) {
        if (value.isEmpty()) {
            return value;
        }
        List<String> wrong = checks(s, as.apply(value.get()));
        if (wrong.isEmpty()) {
            return value;
        }
        approximations.add(name + " then cannot be written back as it is (" + String.join(", ", wrong)
                + "), so it is left as it is");
        return Optional.empty();
    }

    private static EditPayload.Text text(
            Optional<String> title,
            Optional<String> where,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule) {
        return new EditPayload.Text(title, where, what, failure, rule);
    }

    private static Optional<String> none() {
        return Optional.empty();
    }

    /**
     * The anchor {@code then} had at the event, carried along the events since: each carry by a merge or a re-review
     * that moved the anchor from where the walk has it takes it on, as the re-review mapped it to its head. A move the
     * user made, or an event that moved another anchor, leaves the walk where it is (THR review T2-4).
     */
    private Optional<FindingSnapshot.SnapshotAnchor> carried(
            FindingKey finding, String toEvent, Optional<FindingSnapshot.SnapshotAnchor> then) {
        if (then.isEmpty()) {
            return then;
        }
        List<Carry> since = jdbc.sql("""
                        SELECT operation, before_json, after_json FROM finding_event
                        WHERE finding_key = ? AND id > ? ORDER BY id
                        """)
                .param(finding.value())
                .param(toEvent)
                .query((rs, row) -> new Carry(
                        rs.getString("operation"),
                        Optional.ofNullable(rs.getString("before_json")).map(SnapshotJson::decode),
                        Optional.ofNullable(rs.getString("after_json")).map(SnapshotJson::decode)))
                .list();
        Optional<FindingSnapshot.SnapshotAnchor> at = then;
        for (Carry c : since) {
            if (!CARRIES.contains(c.operation())
                    || c.before().isEmpty()
                    || c.after().isEmpty()) {
                continue;
            }
            Optional<FindingSnapshot.SnapshotAnchor> from = c.before().get().anchor();
            Optional<FindingSnapshot.SnapshotAnchor> to = c.after().get().anchor();
            if (to.isPresent() && sameAnchor(from, at) && !sameAnchor(from, to)) {
                at = to;
            }
        }
        return at;
    }

    /** One event after the target, as {@link #carried} reads it. */
    private record Carry(String operation, Optional<FindingSnapshot> before, Optional<FindingSnapshot> after) {}

    /** The operations that carry anchors to a new head: a review's merge, a carry, and what they record it as. */
    private static final java.util.Set<String> CARRIES = java.util.Set.of(
            EventOperation.MERGED.name(), EventOperation.CARRIED_FORWARD.name(), EventOperation.REANCHORED.name());

    /** The same related anchors: the same lines at the same commits, in the same order. */
    private static boolean sameRelated(List<FindingSnapshot.SnapshotAnchor> a, List<FindingSnapshot.SnapshotAnchor> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!sameAnchor(Optional.of(a.get(i)), Optional.of(b.get(i)))) {
                return false;
            }
        }
        return true;
    }

    private Optional<String> newestEvent(FindingKey finding) {
        return jdbc.sql("SELECT MAX(id) FROM finding_event WHERE finding_key = ?")
                .param(finding.value())
                .query((rs, row) -> Optional.ofNullable(rs.getString(1)))
                .single();
    }

    private Optional<EditPayload> payload(EditId id) {
        return jdbc.sql("SELECT kind, payload_json FROM pending_edit WHERE id = ?")
                .param(id.value())
                .query((rs, row) ->
                        EditJson.decode(EditKind.valueOf(rs.getString("kind")), rs.getString("payload_json")))
                .optional();
    }

    private static State state(FindingSnapshot s) {
        return new State(
                s.status(),
                s.severity(),
                s.title(),
                s.where(),
                s.what(),
                s.failure(),
                s.rule(),
                s.anchor(),
                s.related());
    }

    private State current(SqlitePendingEdits.Subject s) {
        String json = s.fileText().orElse(null);
        Optional<FindingSnapshot.SnapshotAnchor> primary = jdbc.sql("""
                        SELECT commit_sha, path, side, line_start, line_end, quoted_sha256, role, derived, status
                        FROM finding_anchor WHERE finding_key = ? AND role = 'PRIMARY' ORDER BY position LIMIT 1
                        """)
                .param(s.key().value())
                .query((rs, row) -> new FindingSnapshot.SnapshotAnchor(
                        dev.joao.skeptic.core.model.CommitSha.of(rs.getString("commit_sha")),
                        dev.joao.skeptic.core.model.RepoPath.of(rs.getString("path")),
                        dev.joao.skeptic.core.model.Side.valueOf(rs.getString("side")),
                        dev.joao.skeptic.core.model.LineRange.of(rs.getInt("line_start"), rs.getInt("line_end")),
                        Optional.ofNullable(rs.getString("status"))
                                .map(dev.joao.skeptic.findings.anchors.AnchorStatus::valueOf),
                        Optional.of(rs.getString("quoted_sha256"))))
                .optional();
        List<FindingSnapshot.SnapshotAnchor> related = jdbc.sql("""
                        SELECT commit_sha, path, side, line_start, line_end, quoted_sha256, status
                        FROM finding_anchor WHERE finding_key = ? AND role <> 'PRIMARY' ORDER BY position
                        """)
                .param(s.key().value())
                .query((rs, row) -> new FindingSnapshot.SnapshotAnchor(
                        dev.joao.skeptic.core.model.CommitSha.of(rs.getString("commit_sha")),
                        dev.joao.skeptic.core.model.RepoPath.of(rs.getString("path")),
                        dev.joao.skeptic.core.model.Side.valueOf(rs.getString("side")),
                        dev.joao.skeptic.core.model.LineRange.of(rs.getInt("line_start"), rs.getInt("line_end")),
                        Optional.ofNullable(rs.getString("status"))
                                .map(dev.joao.skeptic.findings.anchors.AnchorStatus::valueOf),
                        Optional.of(rs.getString("quoted_sha256"))))
                .list();
        String title = jdbc.sql("SELECT title FROM finding WHERE key = ?")
                .param(s.key().value())
                .query(String.class)
                .single();
        Optional<String> where = jdbc.sql("SELECT merged_where FROM finding WHERE key = ?")
                .param(s.key().value())
                .query((rs, row) -> Optional.ofNullable(rs.getString(1)))
                .single();
        return new State(
                s.status(),
                s.severity(),
                title,
                where,
                FileText.field(json, "what"),
                FileText.field(json, "failure"),
                FileText.field(json, "rule"),
                primary,
                related);
    }

    /** The same state as the user sees it, what a re-review said of the anchor aside. */
    private static boolean same(State a, State b) {
        return a.status() == b.status()
                && a.severity() == b.severity()
                && a.title().equals(b.title())
                && a.where().equals(b.where())
                && a.what().equals(b.what())
                && a.failure().equals(b.failure())
                && a.rule().equals(b.rule())
                && sameAnchor(a.anchor(), b.anchor());
    }

    /** The value to restore: the one then, when it is known and differs from now's. */
    private static Optional<String> changed(Optional<String> then, Optional<String> now) {
        return then.filter(t -> !now.equals(Optional.of(t)));
    }

    /** The same lines at the same commit: what a re-review said of them aside. */
    private static boolean sameAnchor(
            Optional<FindingSnapshot.SnapshotAnchor> a, Optional<FindingSnapshot.SnapshotAnchor> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return a.isEmpty() == b.isEmpty();
        }
        FindingSnapshot.SnapshotAnchor x = a.get();
        FindingSnapshot.SnapshotAnchor y = b.get();
        return x.commit().equals(y.commit())
                && x.path().equals(y.path())
                && x.side() == y.side()
                && x.lines().equals(y.lines());
    }

    private static Optional<Anchor> anchor(FindingSnapshot.SnapshotAnchor a) {
        return a.quotedSha256()
                .map(hash -> new Anchor(a.commit(), a.path(), a.side(), a.lines(), hash, AnchorRole.PRIMARY, false));
    }

    private static FindingSnapshot.SnapshotAnchor snapshot(Anchor a) {
        return new FindingSnapshot.SnapshotAnchor(
                a.commit(), a.path(), a.side(), a.lines(), Optional.empty(), Optional.of(a.quotedSha256()));
    }

    private static String word(FindingStatus status) {
        return status.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
