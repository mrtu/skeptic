package dev.joao.skeptic.findings.internal.thread;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.finding.SealedAsk;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.internal.CleanText;
import dev.joao.skeptic.findings.internal.edits.EditJson;
import dev.joao.skeptic.findings.internal.edits.Proposals;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The {@link AskSink} of the findings store (THR-2): an {@code ASK} job's reply is staged in {@code ask_reply}, a second
 * replacing the first, and posted to the finding's thread when the job is sealed, so the thread itself stays
 * append-only. Its proposals are {@link PendingEdits#propose proposals}, judged by the rules a user's edit meets, and
 * the seal attaches them to the reply. A sealed job takes nothing more ({@code ask_seal}).
 */
public final class SqliteAskSink implements AskSink {
    private static final Logger LOG = LoggerFactory.getLogger(SqliteAskSink.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PendingEdits edits;
    private final SqliteThreads threads;
    private final UlidGenerator ids;
    private final Clock clock;
    private final EventScopes events;

    public SqliteAskSink(
            JdbcClient jdbc,
            TransactionTemplate tx,
            PendingEdits edits,
            SqliteThreads threads,
            UlidGenerator ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.edits = edits;
        this.threads = threads;
        this.ids = ids;
        this.clock = clock;
        this.events = new EventScopes(jdbc, ids);
    }

    @Override
    public AskResult reply(AskScope scope, String text) {
        List<String> errors = new ArrayList<>();
        String body = SqliteThreads.checkText(Author.agent(), text, errors);
        checkScope(scope, errors);
        if (errors.isEmpty()) {
            threads.full(scope.finding(), Author.agent())
                    .ifPresent(full -> errors.add(full + ", so no reply can be added"));
        }
        if (!errors.isEmpty()) {
            return new AskResult.Rejected(errors);
        }
        String id = ids.next();
        AskResult result = tx.execute(status -> {
            // In the write's transaction (T2-7), so a seal that commits first always refuses the reply
            List<String> sealed = new ArrayList<>();
            refuseSealed(scope.job(), sealed);
            if (!sealed.isEmpty()) {
                return new AskResult.Rejected(sealed);
            }
            jdbc.sql("""
                            INSERT INTO ask_reply (job_id, id, pr_number, finding_key, text, head, reply_to, created_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT (job_id) DO UPDATE SET id = excluded.id, text = excluded.text,
                                created_at = excluded.created_at
                            """)
                    .param(scope.job().value())
                    .param(id)
                    .param(scope.pr().value())
                    .param(scope.finding().value())
                    .param(body)
                    .param(scope.head().hex())
                    .param(scope.message())
                    .param(clock.instant().toString())
                    .update();
            return new AskResult.Accepted(id);
        });
        if (result == null) {
            throw new IllegalStateException("the transaction returned nothing");
        }
        return result;
    }

    @Override
    public AskResult propose(AskScope scope, ProposalSubmission proposal) {
        List<String> errors = new ArrayList<>();
        checkScope(scope, errors);
        Optional<EditPayload> payload = payload(scope, proposal, errors);
        if (!errors.isEmpty() || payload.isEmpty()) {
            return new AskResult.Rejected(errors);
        }
        // The store's write joins this transaction, so the seal is checked where the proposal is stored (T2-7)
        AskResult result = tx.execute(status -> {
            List<String> sealed = new ArrayList<>();
            refuseSealed(scope.job(), sealed);
            if (!sealed.isEmpty()) {
                return new AskResult.Rejected(sealed);
            }
            EditOutcome outcome = edits.propose(
                    scope.finding(),
                    payload.get(),
                    proposal.rationale(),
                    scope.job(),
                    Optional.empty(),
                    Optional.of(scope.head()));
            return switch (outcome) {
                case EditOutcome.Recorded r ->
                    new AskResult.Accepted(r.edit().id().value());
                case EditOutcome.Refused r -> {
                    // The store marked the shared transaction for rollback: say so here, so it ends quietly
                    status.setRollbackOnly();
                    yield new AskResult.Rejected(r.reasons());
                }
            };
        });
        if (result == null) {
            throw new IllegalStateException("the transaction returned nothing");
        }
        return result;
    }

    /** The edit a proposal would be, with the problems the edit cannot express added to {@code errors}. */
    private Optional<EditPayload> payload(AskScope scope, ProposalSubmission proposal, List<String> errors) {
        return switch (proposal) {
            case ProposalSubmission.Text t -> {
                if (t.fields().isEmpty()) {
                    errors.add("fields is empty: give at least one of title, where, what, failure and rule");
                    yield Optional.empty();
                }
                Map<ProposalSubmission.Field, String> f = t.fields();
                yield Optional.of(new EditPayload.Text(
                        Optional.ofNullable(f.get(ProposalSubmission.Field.TITLE)),
                        Optional.ofNullable(f.get(ProposalSubmission.Field.WHERE)),
                        Optional.ofNullable(f.get(ProposalSubmission.Field.WHAT)),
                        Optional.ofNullable(f.get(ProposalSubmission.Field.FAILURE)),
                        Optional.ofNullable(f.get(ProposalSubmission.Field.RULE))));
            }
            case ProposalSubmission.SeverityChange s ->
                // The store gives the change its "from", the finding's severity when it is recorded
                Optional.of(new EditPayload.SeverityChange(s.to(), s.to()));
            case ProposalSubmission.Evidence e -> {
                if (e.anchors().isEmpty() || e.anchors().size() > MAX_EVIDENCE_ANCHORS) {
                    errors.add("anchors has " + e.anchors().size() + " entries, give 1 to " + MAX_EVIDENCE_ANCHORS);
                }
                for (AnchorInput a : e.anchors()) {
                    if (a.role() != AnchorRole.RELATED) {
                        errors.add("evidence anchors are related, " + a.path() + " is " + a.role());
                    }
                }
                if (!errors.isEmpty()) {
                    yield Optional.empty();
                }
                yield Optional.of(new EditPayload.Text(
                        Optional.empty(),
                        Optional.empty(),
                        e.what(),
                        e.failure(),
                        Optional.empty(),
                        e.anchors().stream().map(a -> anchor(scope, a)).toList()));
            }
            case ProposalSubmission.Reanchor r -> {
                if (r.anchor().role() != AnchorRole.PRIMARY) {
                    errors.add("the new anchor is the primary one, not "
                            + r.anchor().role());
                }
                if (r.where().isBlank()) {
                    errors.add("where is blank: name the new anchor's lines, such as `Svc.java:3`");
                }
                if (!errors.isEmpty()) {
                    yield Optional.empty();
                }
                yield Optional.of(EditPayload.Text.reanchor(r.where(), anchor(scope, r.anchor())));
            }
            case ProposalSubmission.VoidFinding v -> Optional.of(new EditPayload.VoidFinding(v.reason()));
            case ProposalSubmission.Reopen o -> {
                // The log row's reason is the rationale on one line. The store writes back the text it kept
                String reason = CleanText.oneLine(o.rationale());
                if (CleanText.length(reason) > PendingEdits.REASON_MAX) {
                    reason = reason.substring(0, reason.offsetByCodePoints(0, PendingEdits.REASON_MAX));
                }
                FindingText kept =
                        edits.storedText(scope.finding()).orElse(new FindingText("", "", "", Optional.empty(), ""));
                yield Optional.of(EditPayload.Accept.reopen(kept, reason));
            }
        };
    }

    /** An anchor the caller checked against git, at the commit of its side in the scope. */
    private static Anchor anchor(AskScope scope, AnchorInput input) {
        CommitSha commit = input.side() == Side.HEAD ? scope.head() : scope.base();
        return new Anchor(
                commit,
                input.path(),
                input.side(),
                input.lines(),
                AnchorRows.sha256(input.quotedText()),
                input.role(),
                false);
    }

    @Override
    public SealedAsk seal(JobId job) {
        SealedAsk sealed = tx.execute(status -> {
            if (!isSealed(job)) {
                // The head the job pinned, which its reply carries (T1-4)
                Optional<CommitSha> head = jdbc.sql("SELECT head FROM ask_reply WHERE job_id = ?")
                        .param(job.value())
                        .query((rs, row) -> CommitSha.of(rs.getString("head")))
                        .optional();
                EventSpec spec = EventSpec.of(Actor.askJob(job), EventOperation.MESSAGE_POSTED)
                        .head(head)
                        .refs(EventRefs.job(job));
                events.within(spec, scope -> {
                    Optional<String> posted = post(job, scope);
                    jdbc.sql("INSERT INTO ask_seal (job_id, sealed_at, reply_id) VALUES (?, ?, ?)")
                            .param(job.value())
                            .param(clock.instant().toString())
                            .param(posted.orElse(null))
                            .update();
                    posted.ifPresent(reply ->
                            jdbc.sql("""
                                    UPDATE pending_edit SET message = ?
                                    WHERE proposed_by_job = ? AND origin = 'AGENT_PROPOSAL' AND message IS NULL
                                    """).param(reply).param(job.value()).update());
                    return posted;
                });
            }
            return sealedAsk(job);
        });
        if (sealed == null) {
            throw new IllegalStateException("the transaction returned nothing");
        }
        return sealed;
    }

    /** Posts the job's staged reply to its finding's thread, if it has one and the thread has room. */
    private Optional<String> post(JobId job, dev.joao.skeptic.findings.internal.events.EventScope scope) {
        Optional<ThreadMessage> staged = jdbc.sql("""
                        SELECT id, pr_number, finding_key, text, head, reply_to, created_at FROM ask_reply
                        WHERE job_id = ?
                        """)
                .param(job.value())
                .query((rs, row) -> new ThreadMessage(
                        rs.getString("id"),
                        PrNumber.of(rs.getInt("pr_number")),
                        FindingKey.of(rs.getString("finding_key")),
                        Author.agent(),
                        rs.getString("text"),
                        Optional.empty(),
                        Optional.of(job),
                        Optional.of(CommitSha.of(rs.getString("head"))),
                        Optional.of(rs.getString("reply_to")),
                        Instant.parse(rs.getString("created_at"))))
                .optional();
        jdbc.sql("DELETE FROM ask_reply WHERE job_id = ?").param(job.value()).update();
        if (staged.isEmpty()) {
            return Optional.empty();
        }
        ThreadMessage reply = staged.get();
        if (threads.pr(reply.finding()).isEmpty()) {
            LOG.warn("the reply of job {} is dropped: its finding {} is gone", job, reply.finding());
            return Optional.empty();
        }
        Optional<String> full = threads.full(reply.finding(), Author.agent());
        if (full.isPresent()) {
            LOG.warn("the reply of job {} is dropped: {}", job, full.get());
            return Optional.empty();
        }
        SqliteThreads.insert(jdbc, scope, reply);
        return Optional.of(reply.id());
    }

    private SealedAsk sealedAsk(JobId job) {
        Optional<SealedAsk.Reply> reply = jdbc.sql("""
                        SELECT m.id, m.text FROM ask_seal s JOIN thread_message m ON m.id = s.reply_id
                        WHERE s.job_id = ?
                        """)
                .param(job.value())
                .query((rs, row) -> new SealedAsk.Reply(rs.getString("id"), rs.getString("text")))
                .optional();
        List<SealedAsk.Proposed> proposals = jdbc.sql("""
                        SELECT id, kind, payload_json FROM pending_edit
                        WHERE proposed_by_job = ? AND origin = 'AGENT_PROPOSAL' ORDER BY id
                        """)
                .param(job.value())
                .query((rs, row) -> new SealedAsk.Proposed(
                        rs.getString("id"),
                        Proposals.kind(EditJson.decode(
                                        EditKind.valueOf(rs.getString("kind")), rs.getString("payload_json")))
                                .orElseThrow()))
                .list();
        return new SealedAsk(job, reply, proposals);
    }

    private boolean isSealed(JobId job) {
        return jdbc.sql("SELECT COUNT(*) FROM ask_seal WHERE job_id = ?")
                        .param(job.value())
                        .query(Integer.class)
                        .single()
                > 0;
    }

    private void refuseSealed(JobId job, List<String> errors) {
        if (isSealed(job)) {
            errors.add("this reply has ended: nothing more can be added to it");
        }
    }

    /** The scope's finding exists and is of the scope's PR. */
    private void checkScope(AskScope scope, List<String> errors) {
        Optional<PrNumber> pr = threads.pr(scope.finding());
        if (pr.isEmpty()) {
            errors.add("the finding is gone: nothing can be added to it");
        } else if (!pr.get().equals(scope.pr())) {
            errors.add("the finding is not of the PR this job reviews");
        }
    }
}
