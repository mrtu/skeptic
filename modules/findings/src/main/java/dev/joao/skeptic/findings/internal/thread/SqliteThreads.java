package dev.joao.skeptic.findings.internal.thread;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.internal.CleanText;
import dev.joao.skeptic.findings.internal.events.EventScope;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.PostOutcome;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import dev.joao.skeptic.findings.thread.Threads;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link Threads} in the {@code thread_message} table (V14). */
public final class SqliteThreads implements Threads {
    private static final String COLUMNS =
            "id, pr_number, finding_key, author, by_name, text, context, job_id, head, reply_to, created_at";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final UlidGenerator ids;
    private final Clock clock;
    private final EventScopes events;

    public SqliteThreads(JdbcClient jdbc, TransactionTemplate tx, UlidGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.ids = ids;
        this.clock = clock;
        this.events = new EventScopes(jdbc, ids);
    }

    @Override
    public PostOutcome post(
            FindingKey finding,
            Author author,
            String text,
            Optional<String> context,
            Optional<JobId> job,
            Optional<CommitSha> head,
            Optional<String> replyTo) {
        List<String> problems = new ArrayList<>();
        String body = checkText(author, text, problems);
        Optional<String> attached = context.map(CleanText::clean).filter(c -> !c.isBlank());
        if (attached.isPresent() && author.kind() != Author.Kind.USER) {
            problems.add("only a user message attaches context");
        }
        attached.filter(c -> CleanText.length(c) > MAX_CONTEXT)
                .ifPresent(c -> problems.add(
                        "the context has " + CleanText.length(c) + " characters, the most is " + MAX_CONTEXT));
        replyTo.filter(r -> !Ulid.isValid(r)).ifPresent(r -> problems.add("the message it answers is not an id"));
        if (!problems.isEmpty()) {
            return new PostOutcome.Refused(PostOutcome.Refusal.INVALID, problems);
        }
        EventSpec spec =
                EventSpec.of(actor(author, job), EventOperation.MESSAGE_POSTED).head(head);
        if (job.isPresent()) {
            spec = spec.refs(EventRefs.job(job.get()));
        }
        EventSpec scoped = spec;
        PostOutcome outcome = tx.execute(status -> {
            PostOutcome o = events.within(scoped, scope -> {
                Optional<PrNumber> pr = pr(finding);
                if (pr.isEmpty()) {
                    return new PostOutcome.Refused(PostOutcome.Refusal.NOT_FOUND, List.of("no finding " + finding));
                }
                if (replyTo.isPresent() && !has(finding, replyTo.get())) {
                    return new PostOutcome.Refused(
                            PostOutcome.Refusal.INVALID,
                            List.of("the message it answers is not in this finding's thread"));
                }
                Optional<String> full = full(finding, author);
                if (full.isPresent()) {
                    return new PostOutcome.Refused(PostOutcome.Refusal.THREAD_FULL, List.of(full.get()));
                }
                ThreadMessage message = new ThreadMessage(
                        ids.next(), pr.get(), finding, author, body, attached, job, head, replyTo, clock.instant());
                insert(jdbc, scope, message);
                if (author.kind() == Author.Kind.SYSTEM && job.isPresent()) {
                    attach(jdbc, job.get(), message.id());
                }
                return new PostOutcome.Posted(message);
            });
            if (o instanceof PostOutcome.Refused) {
                status.setRollbackOnly();
            }
            return o;
        });
        if (outcome == null) {
            throw new IllegalStateException("the transaction returned nothing");
        }
        return outcome;
    }

    /** The cleaned text, with its problems added: blank, or longer than the author's limit. */
    static String checkText(Author author, String text, List<String> problems) {
        String body = CleanText.clean(text).strip();
        int max = author.kind() == Author.Kind.SYSTEM ? MAX_SYSTEM : MAX_TEXT;
        if (body.isBlank()) {
            problems.add("the message is blank");
        } else if (CleanText.length(body) > max) {
            problems.add("the message has " + CleanText.length(body) + " characters, the most is " + max);
        }
        return body;
    }

    private static Actor actor(Author author, Optional<JobId> job) {
        return switch (author.kind()) {
            case USER -> Actor.user(author.by().orElseThrow());
            case AGENT -> job.map(Actor::askJob).orElseGet(Actor::system);
            case SYSTEM -> Actor.system();
        };
    }

    /**
     * Why the thread takes no message from {@code author} now, empty when it does. A user message needs room for its
     * answer as well, so a thread never holds a question it cannot answer.
     */
    Optional<String> full(FindingKey finding, Author author) {
        int size = size(finding);
        int room = author.kind() == Author.Kind.USER ? 2 : 1;
        if (size + room > MAX_MESSAGES) {
            return Optional.of("the thread has " + size + " messages, the most is " + MAX_MESSAGES
                    + (author.kind() == Author.Kind.USER ? " with room for an answer" : "")
                    + ": it is read-only");
        }
        return Optional.empty();
    }

    /** Stores a message as given, in the caller's transaction and scope, and says so in the finding's event. */
    static void insert(JdbcClient jdbc, EventScope scope, ThreadMessage m) {
        jdbc.sql("INSERT INTO thread_message (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .param(m.id())
                .param(m.pr().value())
                .param(m.finding().value())
                .param(m.author().kind().name())
                .param(m.author().by().orElse(null))
                .param(m.text())
                .param(m.context().orElse(null))
                .param(m.job().map(JobId::value).orElse(null))
                .param(m.head().map(CommitSha::hex).orElse(null))
                .param(m.replyTo().orElse(null))
                .param(m.createdAt().toString())
                .update();
        scope.note(m.finding(), EventOperation.MESSAGE_POSTED, EventRefs.none().withMessage(m.id()));
    }

    /**
     * Attaches the proposals of {@code job} that no message justifies yet to {@code message}: an ask that ended
     * without a reply says so in a {@code SYSTEM} message, and its proposals hang from that message rather than from
     * nothing (THR-5). Proposals the job's reply already carries are left alone.
     */
    static void attach(JdbcClient jdbc, JobId job, String message) {
        jdbc.sql("""
                        UPDATE pending_edit SET message = ?
                        WHERE proposed_by_job = ? AND origin = 'AGENT_PROPOSAL' AND message IS NULL
                        """).param(message).param(job.value()).update();
    }

    Optional<PrNumber> pr(FindingKey finding) {
        return jdbc.sql("SELECT pr_number FROM finding WHERE key = ?")
                .param(finding.value())
                .query((rs, row) -> PrNumber.of(rs.getInt(1)))
                .optional();
    }

    private boolean has(FindingKey finding, String message) {
        return jdbc.sql("SELECT COUNT(*) FROM thread_message WHERE finding_key = ? AND id = ?")
                        .param(finding.value())
                        .param(message)
                        .query(Integer.class)
                        .single()
                > 0;
    }

    @Override
    public List<ThreadMessage> of(FindingKey finding) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM thread_message WHERE finding_key = ? ORDER BY id")
                .param(finding.value())
                .query((rs, row) -> message(rs))
                .list();
    }

    /** One message by id. */
    Optional<ThreadMessage> message(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM thread_message WHERE id = ?")
                .param(id)
                .query((rs, row) -> message(rs))
                .optional();
    }

    @Override
    public int size(FindingKey finding) {
        return jdbc.sql("SELECT COUNT(*) FROM thread_message WHERE finding_key = ?")
                .param(finding.value())
                .query(Integer.class)
                .single();
    }

    @Override
    public boolean readOnly(FindingKey finding) {
        return pr(finding).isEmpty() || full(finding, Author.user("someone")).isPresent();
    }

    private static ThreadMessage message(ResultSet rs) throws SQLException {
        Author.Kind kind = Author.Kind.valueOf(rs.getString("author"));
        return new ThreadMessage(
                rs.getString("id"),
                PrNumber.of(rs.getInt("pr_number")),
                FindingKey.of(rs.getString("finding_key")),
                new Author(kind, Optional.ofNullable(rs.getString("by_name"))),
                rs.getString("text"),
                Optional.ofNullable(rs.getString("context")),
                Optional.ofNullable(rs.getString("job_id")).map(JobId::of),
                Optional.ofNullable(rs.getString("head")).map(CommitSha::of),
                Optional.ofNullable(rs.getString("reply_to")),
                Instant.parse(rs.getString("created_at")));
    }
}
