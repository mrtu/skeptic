package dev.joao.skeptic.findings.export;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.internal.export.ExporterImpl;
import dev.joao.skeptic.findings.internal.export.PrLocks;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.store.TestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A PR 301 store seeded from {@code fixtures/findings/NO-ISSUE_pr_301_review.md}, merged as a review that submitted
 * nothing, and a copy of that file to export into. Its findings: 301-W1, 301-W2, 301-S1 open, 301-W3 fixed in the log.
 */
public final class ExportFixture implements AutoCloseable {
    public static final PrNumber PR = PrNumber.of(301);
    public static final Path FIXTURES =
            Path.of("../../fixtures/findings").toAbsolutePath().normalize();
    public static final String CLEAN = "NO-ISSUE_pr_301_review.md";
    public static final String LINT_FAILING = "FAIL_pr_301_no_not_verified.md";
    public static final RepoPath CACHE = RepoPath.of("src/main/java/io/example/settings/SettingsCache.java");

    public final MutableClock clock = new MutableClock(Instant.parse("2026-03-10T10:00:00Z"));
    public final UlidGenerator ids = new UlidGenerator(clock);
    public final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    public final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit(
                    "h",
                    java.util.List.of(),
                    Map.of(
                            CACHE.value(),
                            IntStream.rangeClosed(1, 40)
                                    .mapToObj(i -> "line" + i + "\n")
                                    .collect(Collectors.joining())))
            .build());
    public final PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, clock);
    public final Path reviewFile;

    public ExportFixture(Path dir) {
        this(dir, CLEAN);
    }

    public ExportFixture(Path dir, String fixture) {
        try {
            reviewFile = Files.copy(FIXTURES.resolve(fixture), dir.resolve("pr_301_review.md"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var view =
                ReviewFileParser.create().parse(reviewFile).file().orElseThrow().buildView();
        FindingsModule.merger(db.dataSource(), ids).mergeAndPersist(PR, view, job());
    }

    public JdbcClient jdbc() {
        return db.jdbc();
    }

    public JobId job() {
        return JobId.of(ids.next());
    }

    public Exporter exporter(ExportLint lint) {
        return exporter(lint, new PrLocks());
    }

    public Exporter exporter(ExportLint lint, PrLocks locks) {
        return exporter(lint, locks, FindingsModule.promoter());
    }

    public Exporter exporter(ExportLint lint, PrLocks locks, dev.joao.skeptic.findings.Promoter promoter) {
        return new ExporterImpl(
                db.jdbc(),
                new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())),
                edits,
                lint,
                promoter,
                clock,
                locks);
    }

    /** The key of the finding with the file id, such as {@code 301-W1}. */
    public FindingKey key(String fileId) {
        return FindingKey.of(jdbc().sql("SELECT key FROM finding WHERE pr_number = 301 AND file_id = ?")
                .param(fileId)
                .query(String.class)
                .single());
    }

    public Optional<String> column(FindingKey key, String column) {
        return jdbc().sql("SELECT " + column + " FROM finding WHERE key = ?")
                .param(key.value())
                .query((rs, row) -> Optional.ofNullable(rs.getString(1)))
                .single();
    }

    /** A draft the agent submitted with the id, which no review file has. */
    public FindingKey draft(String fileId, Severity severity, String title) {
        FindingKey key = FindingKey.of(ids.next());
        History.seed(
                db.dataSource(),
                seeded -> seeded.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, introduced,
                            origin, status)
                        VALUES (?, 301, ?, ?, ?, ?, 'INTRODUCED', 'SUBMISSION', 'DRAFT')
                        """)
                        .param(key.value())
                        .param(fileId)
                        .param(String.valueOf(severity.letter()))
                        .param(severity.name())
                        .param(title)
                        .update());
        return key;
    }

    public CommitSha head() {
        return git.sha("h");
    }

    public static FindingText text(String title) {
        return new FindingText(
                title,
                "`src/main/java/io/example/settings/SettingsCache.java:5-6`",
                "The loader reads the settings twice.",
                Optional.of("Every request pays for two reads."),
                "Concurrency & Performance - one read per request");
    }

    public HumanFinding human(Severity severity, String title) {
        return new HumanFinding(
                severity,
                Introduced.INTRODUCED,
                text(title),
                new HumanFinding.Location(head(), CACHE, Side.HEAD, LineRange.of(5, 6)));
    }

    /** Adds a human finding and returns its pending edit. */
    public PendingEdit add(Severity severity, String title) {
        return recorded(edits.add(PR, human(severity, title), "joao"));
    }

    public static PendingEdit recorded(EditOutcome outcome) {
        if (outcome instanceof EditOutcome.Recorded(PendingEdit edit)) {
            return edit;
        }
        throw new AssertionError("refused: " + outcome);
    }

    public String fileText() {
        try {
            return Files.readString(reviewFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String fixtureText() {
        try {
            return Files.readString(FIXTURES.resolve(CLEAN));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        db.close();
    }
}
