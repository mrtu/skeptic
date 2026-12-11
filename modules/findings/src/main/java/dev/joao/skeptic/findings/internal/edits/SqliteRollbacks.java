package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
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
            Optional<FindingSnapshot.SnapshotAnchor> anchor) {

        State with(EditPayload payload) {
            return switch (payload) {
                case EditPayload.SeverityChange s ->
                    new State(status, s.to(), title, where, what, failure, rule, anchor);
                case EditPayload.VoidFinding v ->
                    new State(FindingStatus.VOIDED, severity, title, where, what, failure, rule, anchor);
                case EditPayload.Accept a
                when a.reopens().isPresent() ->
                    new State(FindingStatus.OPEN, severity, title, where, what, failure, rule, anchor);
                case EditPayload.Text t ->
                    new State(
                            status,
                            severity,
                            t.title().orElse(title),
                            t.where().or(() -> where),
                            t.what().or(() -> what),
                            t.failure().or(() -> failure),
                            t.rule().or(() -> rule),
                            t.primary().map(SqliteRollbacks::snapshot).or(() -> anchor));
                default -> this;
            };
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
            steps.add(new RollbackPlan.Step.Create(EditPayload.Accept.reopen(text.get(), "Reverted to " + event)));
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
            steps.add(new RollbackPlan.Step.Create(
                    EditPayload.Text.reanchor(target.where().orElseThrow(), restored.get())));
            where = Optional.empty();
        }
        if (title.isPresent() || where.isPresent() || what.isPresent() || failure.isPresent() || rule.isPresent()) {
            steps.add(new RollbackPlan.Step.Create(new EditPayload.Text(title, where, what, failure, rule)));
        }
        if (target.what().isEmpty() && current.what().isPresent()) {
            approximations.add("What, Failure and Rule then are not known, so they are left as they are");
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
        earlier.ifPresent(e -> edits.close(e.id(), "REPLACED", by));
        return edits.record(scope, EventOperation.ROLLBACK_REQUESTED, s.get(), p, by, EditOrigin.ROLLBACK);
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
        return new State(s.status(), s.severity(), s.title(), s.where(), s.what(), s.failure(), s.rule(), s.anchor());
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
                primary);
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
