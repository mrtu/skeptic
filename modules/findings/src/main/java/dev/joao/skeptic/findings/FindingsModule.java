package dev.joao.skeptic.findings;

import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.draft.PromotedReviews;
import dev.joao.skeptic.findings.draft.ReviewDrafts;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.internal.FindingMergerImpl;
import dev.joao.skeptic.findings.internal.PromoterImpl;
import dev.joao.skeptic.findings.internal.SqliteFindings;
import dev.joao.skeptic.findings.internal.draft.SqliteReviewDrafts;
import dev.joao.skeptic.findings.internal.edits.SqlitePendingEdits;
import dev.joao.skeptic.findings.internal.edits.SqliteRollbacks;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.SqliteFindingEvents;
import dev.joao.skeptic.findings.internal.export.ExporterImpl;
import dev.joao.skeptic.findings.internal.export.HumanPassProbe;
import dev.joao.skeptic.findings.internal.export.PrLocks;
import dev.joao.skeptic.findings.internal.export.ReopenLintProbe;
import dev.joao.skeptic.findings.internal.thread.SqliteAskSink;
import dev.joao.skeptic.findings.internal.thread.SqliteThreads;
import dev.joao.skeptic.findings.rollback.Rollbacks;
import dev.joao.skeptic.findings.thread.Threads;
import dev.joao.skeptic.store.ModuleSchema;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The findings module's schema and the factory for its SQLite store. */
public final class FindingsModule {
    /** Migrates after jobs (10) and workflows (20). */
    public static final ModuleSchema SCHEMA = new ModuleSchema("findings", 30);

    private FindingsModule() {}

    /** One store, seen through its two ports. */
    public record Store(SubmissionSink submissions, FindingQuery query) {}

    /** The SQLite findings store. Anchors are checked against {@code git} and {@code diffs}. */
    public static Store store(DataSource dataSource, GitObjects git, DiffSource diffs, UlidGenerator ids) {
        SqliteFindings findings = new SqliteFindings(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                git,
                diffs,
                ids);
        return new Store(findings, findings);
    }

    /**
     * The findings' history (THR-1, finding-threads §4): every change to a finding, attributed, newest first. A read
     * first folds any change made outside a recorded operation into an {@code UNATTRIBUTED} event, so pass the writer
     * data source, not a reader pool.
     */
    public static FindingEvents events(DataSource dataSource, UlidGenerator ids) {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        return new SqliteFindingEvents(
                jdbc,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                new EventScopes(jdbc, ids));
    }

    /** Counts of the store's findings per PR and severity, in one query (wave UXb review, U7-6). */
    public static FindingCounts findingCounts(DataSource dataSource) {
        return new dev.joao.skeptic.findings.internal.SqliteFindingCounts(JdbcClient.create(dataSource));
    }

    /**
     * Merges a parsed review file with the job's submissions (DESIGN §7.7, step 5), leaving the anchors of findings
     * only in the file as they are. The app should move to {@link #merger(DataSource, UlidGenerator, AnchorService)},
     * which anchors them.
     */
    public static FindingMerger merger(DataSource dataSource, UlidGenerator ids) {
        return new FindingMergerImpl(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                ids);
    }

    /**
     * Merges a parsed review file with the job's submissions (DESIGN §7.7, step 5). Findings only in the file are
     * anchored with {@code anchors} at the file's head: from their {@code Where}, or by carrying the anchors they had.
     */
    public static FindingMerger merger(DataSource dataSource, UlidGenerator ids, AnchorService anchors) {
        return new FindingMergerImpl(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                ids,
                Optional.of(anchors));
    }

    /**
     * The user's pending edits of findings (DESIGN §7.8) and the agent's proposals (THR-2). {@code git} reads the lines
     * of an added finding. A reopen is refused {@code REOPEN_NEEDS_NEW_ID}, as no linter was probed: the app should
     * pass its {@link #reopenProbe} to {@link #pendingEdits(DataSource, GitObjects, UlidGenerator, Clock,
     * ReopenProbe)}.
     */
    public static PendingEdits pendingEdits(DataSource dataSource, GitObjects git, UlidGenerator ids, Clock clock) {
        return pendingEdits(dataSource, git, ids, clock, ReopenProbe.refusing());
    }

    /** The pending edits and proposals, a reopen under its own id accepted when {@code reopen} says the linter takes it. */
    public static PendingEdits pendingEdits(
            DataSource dataSource, GitObjects git, UlidGenerator ids, Clock clock, ReopenProbe reopen) {
        return new SqlitePendingEdits(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                git,
                ids,
                clock,
                reopen);
    }

    /**
     * The conversation on each finding (THR-2, finding-threads §1). Every post writes a {@code MESSAGE_POSTED} event.
     */
    public static Threads threads(DataSource dataSource, UlidGenerator ids, Clock clock) {
        return new SqliteThreads(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                ids,
                clock);
    }

    /**
     * The {@code AskSink} an {@code ASK} job's MCP tools write to (THR-2, finding-threads §2.3): its reply goes to the
     * finding's thread when the job is sealed, its proposals are {@code edits}' proposals.
     */
    public static AskSink askSink(DataSource dataSource, PendingEdits edits, UlidGenerator ids, Clock clock) {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        return new SqliteAskSink(jdbc, tx, edits, new SqliteThreads(jdbc, tx, ids, clock), ids, clock);
    }

    /**
     * "Revert to here" (THR-2, finding-threads §5.1): plans and applies the pending edits that bring a finding back to
     * an earlier event's state. {@code reopen} decides whether a closed finding can come back under its id.
     */
    public static Rollbacks rollbacks(
            DataSource dataSource, GitObjects git, UlidGenerator ids, Clock clock, ReopenProbe reopen) {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        return new SqliteRollbacks(jdbc, tx, new SqlitePendingEdits(jdbc, tx, git, ids, clock, reopen), ids, reopen);
    }

    /**
     * Whether {@code lint} accepts a closed finding's id coming back into the Findings section (THR-2, finding-threads
     * §3.3), probed as {@link #linterProbe(ExportLint, Path, Clock, java.util.concurrent.Executor)} probes the human
     * pass: once per content of {@code skillDir/scripts}, on {@code executor}. Share one per app.
     */
    public static ReopenProbe reopenProbe(
            ExportLint lint, Path skillDir, Clock clock, java.util.concurrent.Executor executor) {
        return new ReopenLintProbe(lint, skillDir, clock, executor);
    }

    /**
     * Writes pending edits into the review file (DESIGN §7.8). {@code lint} is {@code ReviewLint::lint} in the app.
     * Use one exporter per app: its per-PR lock is held in the instance.
     */
    public static Exporter exporter(DataSource dataSource, PendingEdits edits, ExportLint lint, Clock clock) {
        return exporter(dataSource, edits, lint, clock, promoter());
    }

    /**
     * {@link #exporter(DataSource, PendingEdits, ExportLint, Clock)} with its own promoter: for a test that stops an
     * export after the rename and before its store commits, as a killed process would (E-5).
     */
    public static Exporter exporter(
            DataSource dataSource, PendingEdits edits, ExportLint lint, Clock clock, Promoter promoter) {
        return exporter(dataSource, edits, lint, clock, promoter, ReopenProbe.refusing());
    }

    /**
     * The exporter, which writes a reopen back under the finding's own id when {@code reopen} says the linter takes it,
     * and otherwise refuses it with {@code REOPEN_NEEDS_NEW_ID} (THR-2).
     */
    public static Exporter exporter(
            DataSource dataSource,
            PendingEdits edits,
            ExportLint lint,
            Clock clock,
            Promoter promoter,
            ReopenProbe reopen) {
        return new ExporterImpl(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                edits,
                lint,
                promoter,
                clock,
                new PrLocks(),
                reopen);
    }

    /**
     * Whether {@code lint} accepts the {@code human pass} entry an export writes (wave M2b review, W-1), probed once
     * per content of {@code script} ({@code review_lint.py}). Share one per app: the cache is held in the instance.
     */
    public static LinterProbe linterProbe(ExportLint lint, Path script) {
        return new HumanPassProbe(lint, script);
    }

    /**
     * The probe the app should share (wave M2c review, F13-4): whether {@code lint} accepts the {@code human pass}
     * entry, probed once per content of {@code skillDir/scripts} (every file there, so a module the linter imports
     * counts), on {@code executor}, never on the caller's thread. {@link LinterProbe#humanPass()} answers at once with
     * the last answer or {@code UNKNOWN}, and {@link LinterProbe#humanPass(java.time.Duration)} waits for a probe that
     * runs. An {@code UNKNOWN} answer is kept for a minute of {@code clock}.
     */
    public static LinterProbe linterProbe(
            ExportLint lint, Path skillDir, Clock clock, java.util.concurrent.Executor executor) {
        return new HumanPassProbe(lint, skillDir, clock, executor);
    }

    /**
     * What a re-review did to each of a finding's anchors, in the order of {@code FindingView.anchors()}: empty for an
     * anchor as stated or placed at its own head, else {@code MAPPED}, {@code MOVED} or {@code LOST}. A lost anchor
     * is kept at its old commit, so the UI can show it as drifted (OpenAPI {@code Anchor.drifted}).
     */
    public static List<Optional<AnchorStatus>> anchorStatuses(DataSource dataSource, FindingKey finding) {
        return AnchorRows.statuses(JdbcClient.create(dataSource), finding);
    }

    /**
     * The GitHub review drafts the user prepares and posts by hand (UX-5, UX §5): generated from the review file
     * {@code reviews} finds, at the heads {@code snapshots} synced, with comments checked against {@code git} and
     * {@code diffs} and carried to a newer head with {@code anchors}. Nothing it does reaches GitHub (N2).
     */
    public static ReviewDrafts reviewDrafts(
            DataSource dataSource,
            PrSnapshots snapshots,
            FindingQuery findings,
            PromotedReviews reviews,
            AnchorService anchors,
            GitObjects git,
            DiffSource diffs,
            Clock clock) {
        return reviewDrafts(dataSource, snapshots, findings, reviews, anchors, git, diffs, pr -> List.of(), clock);
    }

    /**
     * The review drafts, whose agent parts take the PR's pending human-pass edits into account: a finding voided is
     * left out, a severity or text edit applied (wave UXa review, UX5-4).
     *
     * @param pending the PR's pending edits, {@link dev.joao.skeptic.findings.edits.PendingEdits#pending(PrNumber)}
     */
    public static ReviewDrafts reviewDrafts(
            DataSource dataSource,
            PrSnapshots snapshots,
            FindingQuery findings,
            PromotedReviews reviews,
            AnchorService anchors,
            GitObjects git,
            DiffSource diffs,
            java.util.function.Function<PrNumber, List<dev.joao.skeptic.findings.edits.PendingEdit>> pending,
            Clock clock) {
        return new SqliteReviewDrafts(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                snapshots,
                findings,
                reviews,
                anchors,
                git,
                diffs,
                pending,
                clock);
    }

    /** Writes a staged review file over its target only if the target still has the expected bytes (step 6). */
    public static Promoter promoter() {
        return new PromoterImpl();
    }
}
