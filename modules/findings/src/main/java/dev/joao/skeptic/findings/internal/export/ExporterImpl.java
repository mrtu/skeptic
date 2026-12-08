package dev.joao.skeptic.findings.internal.export;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.ExportRequest;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ParseResult;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** See {@link Exporter}. */
public final class ExporterImpl implements Exporter {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PendingEdits edits;
    private final ExportLint lint;
    private final Promoter promoter;
    private final Clock clock;
    private final PrLocks locks;

    public ExporterImpl(
            JdbcClient jdbc,
            TransactionTemplate tx,
            PendingEdits edits,
            ExportLint lint,
            Promoter promoter,
            Clock clock,
            PrLocks locks) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.edits = edits;
        this.lint = lint;
        this.promoter = promoter;
        this.clock = clock;
        this.locks = locks;
    }

    /** The file as read, once, under the lock. */
    @SuppressWarnings("ArrayRecordComponent") // private, and the bytes are never changed
    private record Read(byte[] bytes, ReviewFile file, LocalDate skillVersion) {}

    @Override
    public ExportResult export(ExportRequest request) {
        PrLocks.Held held = locks.lock(request.pr());
        try {
            return exportLocked(request);
        } finally {
            held.close();
        }
    }

    @Override
    public Optional<ExportResult> refusal(PrNumber pr, Path reviewFile) {
        Path dir = tempDir();
        try {
            ReadOrRefused read = read(pr, reviewFile);
            if (read.refused().isPresent()) {
                return read.refused();
            }
            return lintAsItIs(pr, read.read().orElseThrow(), dir);
        } finally {
            delete(dir);
        }
    }

    private ExportResult exportLocked(ExportRequest request) {
        PrNumber pr = request.pr();
        List<PendingEdit> pending = edits.pending(pr);
        Map<FindingKey, ExportPass.Subject> subjects = subjects(pending);
        if (pending.isEmpty()) {
            return new ExportResult.NothingPending(0);
        }
        ReadOrRefused read = read(pr, request.reviewFile());
        if (read.refused().isPresent()) {
            return read.refused().get();
        }
        Read file = read.read().orElseThrow();
        LocalDate today = LocalDate.now(clock);
        ExportPass.Outcome outcome = ExportPass.build(file.file(), pending, subjects, today, request.kind());
        if (outcome instanceof ExportPass.Nothing(int waiting)) {
            return new ExportResult.NothingPending(waiting);
        }
        Path dir = tempDir();
        try {
            Optional<ExportResult> refused = lintAsItIs(pr, file, dir);
            if (refused.isPresent()) {
                return refused.get();
            }
            if (outcome instanceof ExportPass.Refused(List<String> reasons)) {
                return new ExportResult.Refused(reasons);
            }
            ExportPass.Built built = (ExportPass.Built) outcome;
            byte[] staged = ReviewFileWriter.create().write(built.file());
            Path stagedPath = write(dir.resolve("staged.md"), staged);
            LintResult result = lint.lint(stagedPath, pr, file.skillVersion(), Optional.of(dir.resolve("previous.md")));
            switch (result.outcome()) {
                case FAILED -> {
                    return new ExportResult.LintFailed(errors(result), result.rawOutput());
                }
                case LINTER_ERROR -> {
                    return new ExportResult.Refused(List.of("the linter could not run: " + result.rawOutput()));
                }
                case PASSED -> {}
            }
            return commit(request, built, staged, file.bytes());
        } finally {
            delete(dir);
        }
    }

    /** Thrown inside the transaction to roll it back with the result to return. */
    private static final class Abort extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient ExportResult result;

        Abort(ExportResult result) {
            super(null, null, false, false);
            this.result = result;
        }
    }

    /**
     * Marks the edits exported and stores what they changed, then promotes, all in one transaction: a promotion that
     * is refused rolls the store back, and a store that can't be updated never promotes.
     */
    private ExportResult commit(ExportRequest request, ExportPass.Built built, byte[] staged, byte[] previous) {
        try {
            ExportResult done = tx.execute(status -> {
                String now = clock.instant().toString();
                int marked = 0;
                for (EditId id : built.applied()) {
                    marked += jdbc.sql("""
                                    UPDATE pending_edit SET state = 'EXPORTED', exported_by_job = ?, closed_by = ?,
                                        closed_at = ?
                                    WHERE id = ? AND state = 'PENDING'
                                    """)
                            .param(request.job().value())
                            .param(request.job().value())
                            .param(now)
                            .param(id.value())
                            .update();
                }
                if (marked != built.applied().size()) {
                    throw new Abort(new ExportResult.Refused(
                            List.of("an edit was undone while the export ran, so nothing was written: export again")));
                }
                for (ExportPass.Change c : built.changes()) {
                    store(request, c);
                }
                Promoter.PromotionResult promoted =
                        promoter.promote(staged, request.reviewFile(), Optional.of(previous));
                if (promoted instanceof Promoter.PromotionResult.Conflict(String diff)) {
                    throw new Abort(new ExportResult.Conflict(diff));
                }
                return new ExportResult.Exported(built.applied(), built.newIds());
            });
            if (done == null) {
                throw new IllegalStateException("the export transaction returned nothing");
            }
            return done;
        } catch (Abort abort) {
            return abort.result;
        }
    }

    private void store(ExportRequest request, ExportPass.Change c) {
        if (c.inserted()) {
            // The id was free in the file. A draft the agent numbered the same, which no file has, gives it up
            jdbc.sql("UPDATE finding SET file_id = NULL WHERE pr_number = ? AND file_id = ? AND key <> ?")
                    .param(request.pr().value())
                    .param(c.fileId().toString())
                    .param(c.key().value())
                    .update();
            jdbc.sql("""
                            UPDATE finding SET file_id = ?, letter = ?,
                                origin = CASE WHEN origin = 'HUMAN' THEN 'HUMAN' ELSE 'BOTH' END
                            WHERE key = ?
                            """)
                    .param(c.fileId().toString())
                    .param(String.valueOf(c.fileId().letter().letter()))
                    .param(c.key().value())
                    .update();
        }
        jdbc.sql("UPDATE finding SET status = ?, current_severity = ?, title = ? WHERE key = ?")
                .param(c.status().name())
                .param(c.severity().name())
                .param(c.title())
                .param(c.key().value())
                .update();
        jdbc.sql("""
                        INSERT INTO disposition (file_id, job_id, disposition, rationale, by, merged)
                        VALUES (?, ?, ?, ?, 'human', 1)
                        ON CONFLICT (file_id, job_id) DO UPDATE SET
                            disposition = excluded.disposition, rationale = excluded.rationale
                        """)
                .param(c.fileId().toString())
                .param(request.job().value())
                .param(c.logged().name())
                .param(c.rationale())
                .update();
    }

    private record ReadOrRefused(Optional<Read> read, Optional<ExportResult> refused) {}

    private static ReadOrRefused refused(String reason) {
        return new ReadOrRefused(Optional.empty(), Optional.of(new ExportResult.Refused(List.of(reason))));
    }

    private ReadOrRefused read(PrNumber pr, Path reviewFile) {
        if (!Files.isRegularFile(reviewFile, LinkOption.NOFOLLOW_LINKS)) {
            return refused("there is no review file at " + reviewFile + " to export into");
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(reviewFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ParseResult parsed = ReviewFileParser.create().parse(bytes);
        if (parsed.file().isEmpty()) {
            return refused("the review file does not parse");
        }
        ReviewFile file = parsed.file().get();
        Optional<Metadata> metadata = file.buildView().metadata();
        if (metadata.isPresent() && !metadata.get().pr().equals(pr)) {
            return refused("the review file is for PR " + metadata.get().pr() + ", not " + pr);
        }
        LocalDate skill = metadata.flatMap(Metadata::skillVersion).orElse(LocalDate.now(clock));
        return new ReadOrRefused(Optional.of(new Read(bytes, file, skill)), Optional.empty());
    }

    /** Lints the file as read. A file that fails is read-only. Leaves a copy at {@code previous.md} in {@code dir}. */
    private Optional<ExportResult> lintAsItIs(PrNumber pr, Read file, Path dir) {
        Path previous = write(dir.resolve("previous.md"), file.bytes());
        LintResult result = lint.lint(previous, pr, file.skillVersion(), Optional.empty());
        return switch (result.outcome()) {
            case PASSED -> Optional.empty();
            case FAILED -> Optional.of(new ExportResult.ReadOnly(errors(result)));
            case LINTER_ERROR ->
                Optional.of(new ExportResult.Refused(List.of("the linter could not run: " + result.rawOutput())));
        };
    }

    private static List<LintViolation> errors(LintResult result) {
        return result.violations().stream().filter(LintViolation::isError).toList();
    }

    /** The findings the edits are for, as the store has them now. */
    private Map<FindingKey, ExportPass.Subject> subjects(List<PendingEdit> pending) {
        Map<FindingKey, ExportPass.Subject> out = new LinkedHashMap<>();
        for (PendingEdit e : pending) {
            if (out.containsKey(e.finding())) {
                continue;
            }
            jdbc.sql("SELECT file_id, status, origin, current_severity, title FROM finding WHERE key = ?")
                    .param(e.finding().value())
                    .query((rs, row) -> new ExportPass.Subject(
                            e.finding(),
                            Optional.ofNullable(rs.getString("file_id")).flatMap(FindingFileId::parse),
                            FindingStatus.valueOf(rs.getString("status")),
                            rs.getString("origin"),
                            Severity.valueOf(rs.getString("current_severity")),
                            rs.getString("title")))
                    .optional()
                    .ifPresent(s -> out.put(e.finding(), s));
        }
        return out;
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-export-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path write(Path path, byte[] bytes) {
        try {
            return Files.write(path, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            // A temporary directory left behind is harmless, the system cleans it
        }
    }
}
