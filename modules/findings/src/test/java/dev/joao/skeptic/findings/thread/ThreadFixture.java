package dev.joao.skeptic.findings.thread;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * A PR 301 store with an open warning {@code 301-W1} and a fixed {@code 301-W2} whose text Skeptic kept, each with a
 * user message, for the thread and sink tests.
 */
final class ThreadFixture implements AutoCloseable {
    static final PrNumber PR = PrNumber.of(301);
    static final CommitSha HEAD = CommitSha.of("3333333333333333333333333333333333333333");
    static final CommitSha BASE = CommitSha.of("4444444444444444444444444444444444444444");
    static final String W2_TEXT = """
            {"title":"Cache is unbounded","where":"SettingsCache.java:12","what":"The map grows with every tenant.",\
            "failure":"A deployment with many tenants runs out of heap.","rule":"Performance - bounded caches",\
            "raised":"2026-03-01"}""";

    final MutableClock clock = new MutableClock(Instant.parse("2026-03-10T10:00:00Z"));
    final UlidGenerator ids = new UlidGenerator(clock);
    final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    final PendingEdits edits;
    final Threads threads;
    final AskSink sink;
    final FindingKey open = FindingKey.of(ids.next());
    final FindingKey closed = FindingKey.of(ids.next());
    final String openQuestion;
    final String closedQuestion;

    ThreadFixture() {
        this(ReopenProbe.accepting());
    }

    ThreadFixture(ReopenProbe reopen) {
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("h", java.util.List.of(), Map.of("Svc.java", "class Svc {\n"))
                .build());
        edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, clock, reopen);
        threads = FindingsModule.threads(db.dataSource(), ids, clock);
        sink = FindingsModule.askSink(db.dataSource(), edits, ids, clock);
        History.seed(db.dataSource(), rows -> {
            rows.sql("""
                            INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                            VALUES (?, 301, '301-W1', 'W', 'WARNING', 'Cache is never invalidated', 'FILE_ONLY', 'OPEN')
                            """).param(open.value()).update();
            rows.sql("""
                            INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status,
                                file_text_json, file_block_hash)
                            VALUES (?, 301, '301-W2', 'W', 'WARNING', 'Cache is unbounded', 'FILE_ONLY', 'FIXED', ?,
                                'b2')
                            """).param(closed.value()).param(W2_TEXT).update();
        });
        openQuestion = ask(open, "Is the org checked before save?");
        closedQuestion = ask(closed, "Was this really fixed?");
    }

    /** Posts a user message and returns its id. */
    String ask(FindingKey finding, String text) {
        PostOutcome posted = threads.post(
                finding,
                Author.user("joao"),
                text,
                Optional.empty(),
                Optional.empty(),
                Optional.of(HEAD),
                Optional.empty());
        if (posted instanceof PostOutcome.Posted(ThreadMessage m)) {
            return m.id();
        }
        throw new AssertionError("refused: " + posted);
    }

    AskScope scope(JobId job, FindingKey finding, String message) {
        return new AskScope(job, PR, BASE, HEAD, finding, message);
    }

    AskScope openScope(JobId job) {
        return scope(job, open, openQuestion);
    }

    AskScope closedScope(JobId job) {
        return scope(job, closed, closedQuestion);
    }

    @Override
    public void close() {
        db.close();
    }
}
