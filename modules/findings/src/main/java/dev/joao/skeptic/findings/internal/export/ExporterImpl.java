package dev.joao.skeptic.findings.internal.export;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.export.ExportBackups;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.ExportRequest;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.internal.FileText;
import dev.joao.skeptic.findings.internal.edits.ProposalLapses;
import dev.joao.skeptic.findings.internal.events.EventScope;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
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
    private final EventScopes events;
    private final ReopenProbe reopen;

    /** An exporter that writes no reopen under its old id: no linter was probed for one. */
    public ExporterImpl(
            JdbcClient jdbc,
            TransactionTemplate tx,
            PendingEdits edits,
            ExportLint lint,
            Promoter promoter,
            Clock clock,
            PrLocks locks) {
        this(jdbc, tx, edits, lint, promoter, clock, locks, ReopenProbe.refusing());
    }

    /** An exporter that writes a reopen under its old id when {@code reopen} says the linter takes it (THR-2). */
    public ExporterImpl(
            JdbcClient jdbc,
            TransactionTemplate tx,
            PendingEdits edits,
            ExportLint lint,
            Promoter promoter,
            Clock clock,
            PrLocks locks,
            ReopenProbe reopen) {
        this.reopen = reopen;
        this.jdbc = jdbc;
        this.tx = tx;
        this.edits = edits;
        this.lint = lint;
        this.promoter = promoter;
        this.clock = clock;
        this.locks = locks;
        this.events = new EventScopes(jdbc, new UlidGenerator(clock));
    }

    /** The file as read, once, under the lock. */
    @SuppressWarnings("ArrayRecordComponent") // private, and the bytes are never changed
    private record Read(byte[] bytes, ReviewFile file, LocalDate skillVersion) {}

    @Override
    public ExportResult export(ExportRequest request) {
        return export(request, Actor.system());
    }

    @Override
    public ExportResult export(ExportRequest request, Actor actor) {
        PrLocks.Held held = locks.lock(request.pr());
        try {
            return exportLocked(request, actor);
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

    @Override
    public Optional<ExportResult.Exported> recover(ExportRequest request) {
        return recover(request, Actor.system());
    }

    @Override
    public Optional<ExportResult.Exported> recover(ExportRequest request, Actor actor) {
        PrLocks.Held held = locks.lock(request.pr());
        try {
            if (staged(request.pr()).isEmpty()) {
                return Optional.empty();
            }
            ReadOrRefused read = read(request.pr(), request.reviewFile());
            if (read.refused().isPresent()) {
                return Optional.empty();
            }
            return recover(request, read.read().orElseThrow(), actor);
        } finally {
            held.close();
        }
    }

    private ExportResult exportLocked(ExportRequest request, Actor actor) {
        PrNumber pr = request.pr();
        List<PendingEdit> pending = edits.pending(pr);
        // An attempt is recovered even when nothing is pending: every edit it wrote may have been undone since, and
        // the store must still learn what the file says (wave M3 review, F16-4)
        if (pending.isEmpty() && staged(pr).isEmpty()) {
            return new ExportResult.NothingPending(0);
        }
        ReadOrRefused read = read(pr, request.reviewFile());
        if (read.refused().isPresent()) {
            return pending.isEmpty()
                    ? new ExportResult.NothingPending(0)
                    : read.refused().get();
        }
        Read file = read.read().orElseThrow();
        // An earlier export that promoted this very file and died before its commit is completed, not redone (E-5).
        // The edits made since are exported on top of it (F13-3)
        Optional<ExportResult.Exported> recovered = recover(request, file, actor);
        if (recovered.isPresent()) {
            List<PendingEdit> left = edits.pending(pr);
            if (left.isEmpty()) {
                return recovered.get();
            }
            return after(recovered.get(), exportRead(request, actor, file, left, subjects(left)));
        }
        if (pending.isEmpty()) {
            return new ExportResult.NothingPending(0);
        }
        return exportRead(request, actor, file, pending, subjects(pending));
    }

    /**
     * What the export of the edits left by a completed attempt adds to it. A refusal or a failure is returned as it
     * is: the attempt's edits are recorded exported either way.
     */
    private static ExportResult after(ExportResult.Exported recovered, ExportResult rest) {
        return switch (rest) {
            case ExportResult.Exported e -> {
                Map<FindingKey, FindingFileId> ids = new LinkedHashMap<>(recovered.newIds());
                ids.putAll(e.newIds());
                yield new ExportResult.Exported(
                        Stream.concat(recovered.edits().stream(), e.edits().stream())
                                .toList(),
                        ids,
                        e.lapsed());
            }
            case ExportResult.NothingPending n ->
                new ExportResult.Exported(recovered.edits(), recovered.newIds(), n.lapsed());
            default -> rest;
        };
    }

    private ExportResult exportRead(
            ExportRequest request,
            Actor actor,
            Read file,
            List<PendingEdit> pending,
            Map<FindingKey, ExportPass.Subject> subjects) {
        PrNumber pr = request.pr();
        // Edits of findings the file has closed lapse, whatever the rest of the export does (W-2), but only once the
        // file as it is lints: a file cut short or half written closes nothing (F13-1)
        List<ExportResult.Lapsed> lapsed = ExportPass.lapsed(file.file(), pending, subjects);
        // The agent's proposals of findings the file has closed since they were made lapse as edits do, a reopen
        // excepted. One made of a finding already closed is kept for the reopen it waits for (THR-2)
        List<PendingEdit> proposed = edits.proposals(pr).stream()
                .filter(p -> !ProposalLapses.closed(p.basis().status()))
                .map(Proposal::edit)
                .toList();

        List<ExportResult.Lapsed> lapsedProposals = ExportPass.lapsed(file.file(), proposed, subjects(proposed));
        Set<EditId> gone = lapsed.stream().map(ExportResult.Lapsed::edit).collect(Collectors.toSet());
        List<PendingEdit> rest =
                pending.stream().filter(e -> !gone.contains(e.id())).toList();
        LocalDate today = LocalDate.now(clock);
        ExportPass.Outcome outcome = ExportPass.build(file.file(), rest, subjects, today, request.kind());
        if (lapsed.isEmpty() && lapsedProposals.isEmpty() && outcome instanceof ExportPass.Nothing(int waiting)) {
            return new ExportResult.NothingPending(waiting);
        }
        Path dir = tempDir();
        try {
            Optional<ExportResult> refused = lintAsItIs(pr, file, dir);
            if (refused.isPresent()) {
                return refused.get();
            }
            if (!lapsed.isEmpty() || !lapsedProposals.isEmpty()) {
                lapse(lapsed, lapsedProposals, request, actor);
            }
            if (outcome instanceof ExportPass.Nothing(int waiting)) {
                return new ExportResult.NothingPending(waiting, lapsed);
            }
            if (outcome instanceof ExportPass.Built && rest.stream().anyMatch(e -> e.kind() == EditKind.REOPEN)) {
                Optional<String> cannot = reopenRefused();
                if (cannot.isPresent()) {
                    return new ExportResult.Refused(List.of(cannot.get()));
                }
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
            return commit(request, actor, built, staged, file.bytes(), lapsed);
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
     * is refused rolls the store back, and a store that can't be updated never promotes. Before that transaction the
     * attempt is recorded with the staged file's hash, committed on its own, so a process killed between the
     * promotion and the commit leaves a record the next export completes the store from (E-5). The bytes replaced are
     * kept in {@link ExportBackups} (E-1).
     */
    private ExportResult commit(
            ExportRequest request,
            Actor actor,
            ExportPass.Built built,
            byte[] staged,
            byte[] previous,
            List<ExportResult.Lapsed> lapsed) {
        recordAttempt(request, built, staged, previous);
        try {
            ExportResult done = tx.execute(status -> events.within(spec(request, actor), history -> {
                markAndStore(request, built, history);
                ExportBackups.write(request.reviewFile(), request.job(), previous);
                Promoter.PromotionResult promoted =
                        promoter.promote(staged, request.reviewFile(), Optional.of(previous));
                if (promoted instanceof Promoter.PromotionResult.Conflict(String diff)) {
                    ExportBackups.remove(request.reviewFile(), request.job());
                    throw new Abort(new ExportResult.Conflict(diff));
                }
                attemptState(request.job(), "DONE");
                List<ExportResult.Lapsed> all = new ArrayList<>(lapsed);
                all.addAll(built.lapsed());
                return new ExportResult.Exported(built.applied(), built.newIds(), all);
            }));
            if (done == null) {
                throw new IllegalStateException("the export transaction returned nothing");
            }
            return done;
        } catch (Abort abort) {
            attemptState(request.job(), "REFUSED");
            return abort.result;
        }
    }

    /** Marks the built edits exported by the request's job and stores what they changed. Runs in a transaction. */
    private void markAndStore(ExportRequest request, ExportPass.Built built, EventScope history) {
        int marked = 0;
        for (EditId id : built.applied()) {
            if (markExported(request, id)) {
                marked++;
            }
        }
        if (marked != built.applied().size()) {
            throw new Abort(new ExportResult.Refused(
                    List.of("an edit was undone while the export ran, so nothing was written: export again")));
        }
        storeChanges(request, built);
        lapseMoot(request, built, history);
    }

    /**
     * What this export makes moot, closed in its scope (THR review T2-6): a void of a finding it reopens, and the
     * agent's proposals of a finding it closes (a reopen excepted) or reopens (a reopen), by the rule a merge follows.
     */
    private void lapseMoot(ExportRequest request, ExportPass.Built built, EventScope history) {
        String now = clock.instant().toString();
        for (ExportResult.Lapsed l : built.lapsed()) {
            jdbc.sql("SELECT finding_key FROM pending_edit WHERE id = ? AND state = 'PENDING'")
                    .param(l.edit().value())
                    .query((rs, row) -> FindingKey.of(rs.getString(1)))
                    .optional()
                    .ifPresent(finding -> history.note(
                            finding,
                            Optional.of(EventOperation.LAPSED),
                            Optional.of(l.reason()),
                            EventRefs.edit(l.edit())));
            jdbc.sql("""
                            UPDATE pending_edit SET state = 'REPLACED', closed_by = ?, closed_at = ?, closed_reason = ?
                            WHERE id = ? AND state = 'PENDING'
                            """)
                    .param(request.job().value())
                    .param(now)
                    .param(l.reason())
                    .param(l.edit().value())
                    .update();
        }
        for (ExportPass.Change c : built.changes()) {
            boolean closes = ProposalLapses.closed(c.status());
            if (!closes && !c.reopened()) {
                continue;
            }
            for (ProposalLapses.Row r : ProposalLapses.proposed(jdbc, c.key())) {
                boolean reopen = r.kind().equals(EditKind.REOPEN.name());
                if (closes && !reopen) {
                    ProposalLapses.lapse(
                            jdbc,
                            history,
                            c.key(),
                            r.id(),
                            "your export closed the finding (" + c.logged().label() + "), so this proposal lapsed",
                            request.job().value(),
                            now);
                } else if (c.reopened() && reopen) {
                    ProposalLapses.lapse(
                            jdbc,
                            history,
                            c.key(),
                            r.id(),
                            "your export reopened the finding, so this reopen lapsed",
                            request.job().value(),
                            now);
                }
            }
        }
    }

    /**
     * Why a reopen under its old id cannot be exported now, prefixed with {@link EditOutcome#REOPEN_NEEDS_NEW_ID} when
     * the linter refuses a closed id coming back (THR-2). Empty when it can.
     */
    private Optional<String> reopenRefused() {
        LinterProbe.HumanPass sameId = reopen.sameId(REOPEN_PROBE_WAIT);
        return switch (sameId.support()) {
            case ACCEPTED -> Optional.empty();
            case REJECTED ->
                Optional.of(EditOutcome.REOPEN_NEEDS_NEW_ID + ": the linter does not accept a closed id coming back"
                        + " into the Findings section, so a reopen cannot be exported: undo it and add the finding"
                        + " again with a new id (" + sameId.detail() + ")");
            case UNKNOWN ->
                Optional.of("whether the linter accepts a reopened id is not known yet (" + sameId.detail()
                        + "), so nothing was written: export again shortly");
        };
    }

    /** How long an export waits for the reopen probe: it runs as a job, which can wait. */
    private static final java.time.Duration REOPEN_PROBE_WAIT = java.time.Duration.ofSeconds(30);

    /** Stores what the built file changed for its findings. Runs in a transaction. */
    private void storeChanges(ExportRequest request, ExportPass.Built built) {
        Map<FindingFileId, Finding> inFile = new LinkedHashMap<>();
        built.file().buildView().findings().forEach(f -> inFile.put(f.id(), f));
        for (ExportPass.Change c : built.changes()) {
            store(request, c);
            Finding now = inFile.get(c.fileId());
            if (now != null) {
                // The text a later reopen writes back and a proposal's basis hashes
                FileText.store(jdbc, c.key().value(), now);
            }
            anchors(c);
        }
        // E-2: an added or accepted finding keeps the anchor it was stated with while its Where is the one written
        // here. The next merge carries a stored anchor whose Where is unchanged, rather than reading the Where again
        // at the head of this entry, which is the file's head and not the one the user anchored at
        Map<FindingFileId, String> written = new LinkedHashMap<>();
        built.file().buildView().findings().forEach(f -> f.where().ifPresent(w -> written.put(f.id(), w)));
        for (ExportPass.Change c : built.changes()) {
            String where = written.get(c.fileId());
            if ((c.inserted() || c.reopened() || c.moveTo().isPresent()) && where != null) {
                jdbc.sql("UPDATE finding SET merged_where = ? WHERE key = ?")
                        .param(where)
                        .param(c.key().value())
                        .update();
            }
        }
    }

    /**
     * The anchors an export's change states (THR-2): an anchor edit's primary anchor in place of the one the finding
     * had, as E-2 keeps an added finding's, and evidence appended as related anchors. Runs in a transaction.
     */
    private void anchors(ExportPass.Change c) {
        if (c.moveTo().isEmpty() && c.evidence().isEmpty()) {
            return;
        }
        List<AnchorRows.Stored> had = AnchorRows.read(jdbc, c.key());
        List<AnchorRows.Stored> now = new ArrayList<>();
        c.moveTo().ifPresent(a -> now.add(new AnchorRows.Stored(a, Optional.empty())));
        for (AnchorRows.Stored s : had) {
            if (c.moveTo().isEmpty() || s.anchor().role() != AnchorRole.PRIMARY) {
                now.add(s);
            }
        }
        for (Anchor a : c.evidence()) {
            if (now.stream().noneMatch(s -> s.anchor().equals(a))) {
                now.add(new AnchorRows.Stored(a, Optional.empty()));
            }
        }
        AnchorRows.replaceAnchors(jdbc, c.key(), now);
    }

    private void recordAttempt(ExportRequest request, ExportPass.Built built, byte[] staged, byte[] previous) {
        tx.executeWithoutResult(status -> jdbc.sql("""
                        INSERT INTO export_attempt (job_id, pr_number, staged_sha256, previous, edit_ids, state,
                            created_at, staged, new_ids)
                        VALUES (?, ?, ?, ?, ?, 'STAGED', ?, ?, ?)
                        ON CONFLICT (job_id) DO UPDATE SET staged_sha256 = excluded.staged_sha256,
                            previous = excluded.previous, edit_ids = excluded.edit_ids, state = 'STAGED',
                            staged = excluded.staged, new_ids = excluded.new_ids
                        """)
                .param(request.job().value())
                .param(request.pr().value())
                .param(sha256(staged))
                .param(previous)
                .param(built.applied().stream().map(EditId::value).collect(Collectors.joining(",")))
                .param(clock.instant().toString())
                .param(staged)
                .param(built.newIds().entrySet().stream()
                        .map(e -> e.getKey().value() + "=" + e.getValue())
                        .collect(Collectors.joining(",")))
                .update());
    }

    /** The ids an attempt gave, as {@link #recordAttempt} wrote them. Empty for an attempt from before V9. */
    private static Optional<Map<FindingKey, FindingFileId>> newIds(@Nullable String column) {
        if (column == null) {
            return Optional.empty();
        }
        Map<FindingKey, FindingFileId> out = new LinkedHashMap<>();
        for (String pair : column.split(",", -1)) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                FindingFileId.parse(pair.substring(eq + 1))
                        .ifPresent(id -> out.put(new FindingKey(pair.substring(0, eq)), id));
            }
        }
        return Optional.of(out);
    }

    /** The PR's attempts still {@code STAGED}, the newest first. */
    private List<Attempt> staged(PrNumber pr) {
        return jdbc.sql("""
                        SELECT job_id, staged_sha256, previous, edit_ids, staged, new_ids FROM export_attempt
                        WHERE pr_number = ? AND state = 'STAGED' ORDER BY job_id DESC
                        """)
                .param(pr.value())
                .query((rs, row) -> new Attempt(
                        JobId.of(rs.getString("job_id")),
                        rs.getString("staged_sha256"),
                        rs.getBytes("previous"),
                        Set.of(rs.getString("edit_ids").split(",")),
                        Optional.ofNullable(rs.getBytes("staged")),
                        newIds(rs.getString("new_ids"))))
                .list();
    }

    /**
     * Ends an attempt. Only a {@code STAGED} attempt needs the file it read and the one it staged, so an ended one
     * keeps neither: a copy of the review file per export would otherwise grow without end (wave M3b review).
     */
    private void attemptState(JobId job, String state) {
        jdbc.sql("UPDATE export_attempt SET state = ?, previous = X'', staged = NULL WHERE job_id = ?")
                .param(state)
                .param(job.value())
                .update();
    }

    /** A recorded attempt that promoted and never committed. */
    @SuppressWarnings("ArrayRecordComponent") // private, and the bytes are never changed
    private record Attempt(
            JobId job,
            String stagedSha256,
            byte[] previous,
            Set<String> editIds,
            Optional<byte[]> staged,
            Optional<Map<FindingKey, FindingFileId>> newIds) {}

    /** What the file on disk says of an attempt. */
    private enum Promoted {
        YES,
        NO,
        UNKNOWN
    }

    /**
     * Completes an export that promoted the file now on disk and died before its store was committed (E-5): its
     * edits still pending are marked exported by its job, and what it changed is stored, built again from the file it
     * read with every edit it wrote, whatever became of them since (F13-3: an edit replaced or undone after the crash
     * is in the file all the same). An attempt whose staged file is on disk, or whose log entry is there in a file
     * changed since, promoted (F16-4). One whose file is still the one it read, or shows nothing of it, never did and
     * is dropped. An attempt from before V9 whose file is neither stays {@code STAGED}.
     */
    private Optional<ExportResult.Exported> recover(ExportRequest request, Read file, Actor actor) {
        Optional<ExportResult.Exported> done = Optional.empty();
        for (Attempt a : staged(request.pr())) {
            Promoted promoted = promoted(a, file);
            if (done.isEmpty() && promoted == Promoted.YES) {
                done = Optional.of(complete(request, a, file, actor));
            } else if (done.isPresent() || promoted == Promoted.NO) {
                attemptState(a.job(), "ABANDONED");
            }
        }
        return done;
    }

    private static Promoted promoted(Attempt a, Read file) {
        String onDisk = sha256(file.bytes());
        if (a.stagedSha256().equals(onDisk)) {
            return Promoted.YES;
        }
        if (sha256(a.previous()).equals(onDisk)) {
            return Promoted.NO;
        }
        if (a.staged().isEmpty()) {
            return Promoted.UNKNOWN;
        }
        // The file changed after the crash: the attempt promoted if the log entries it added are there
        List<LogEntry> before = entries(a.previous());
        List<LogEntry> added = new ArrayList<>(entries(a.staged().get()));
        added.removeAll(before);
        List<LogEntry> now = file.file().buildView().logEntries();
        return !added.isEmpty() && now.containsAll(added) ? Promoted.YES : Promoted.NO;
    }

    private static List<LogEntry> entries(byte[] bytes) {
        return ReviewFileParser.create()
                .parse(bytes)
                .file()
                .map(f -> f.buildView().logEntries())
                .orElse(List.of());
    }

    private ExportResult.Exported complete(ExportRequest request, Attempt a, Read file, Actor actor) {
        List<PendingEdit> written = Stream.concat(
                        edits.pending(request.pr()).stream(),
                        edits.closed(request.pr()).stream().map(ClosedEdit::edit))
                .filter(e -> a.editIds().contains(e.id().value()))
                .sorted(Comparator.comparing(e -> e.id().value()))
                .toList();
        Optional<ExportPass.Built> rebuilt = ReviewFileParser.create()
                .parse(a.previous())
                .file()
                .map(previous ->
                        ExportPass.build(previous, written, subjects(written), LocalDate.now(clock), request.kind()))
                .filter(ExportPass.Built.class::isInstance)
                .map(ExportPass.Built.class::cast)
                .map(built -> a.newIds()
                        .map(ids -> asWritten(built, ids, file.file()))
                        .orElse(built));
        ExportRequest as = new ExportRequest(request.pr(), request.reviewFile(), a.job(), request.kind());
        EventSpec recovery = spec(as, actor)
                .reason("completed export " + a.job() + ", which promoted the file and stopped before its store"
                        + " committed");
        ExportResult.Exported done = tx.execute(status -> events.within(recovery, history -> {
            List<EditId> marked = new ArrayList<>();
            for (PendingEdit e : written) {
                if (markExported(as, e.id())) {
                    marked.add(e.id());
                }
            }
            rebuilt.ifPresent(built -> storeChanges(as, built));
            attemptState(a.job(), "DONE");
            return new ExportResult.Exported(
                    marked, rebuilt.map(ExportPass.Built::newIds).orElse(Map.of()));
        }));
        if (done == null) {
            throw new IllegalStateException("the recovery transaction returned nothing");
        }
        return done;
    }

    /**
     * The rebuilt changes with the ids the attempt gave (F16-4): rebuilt without an add undone since, a later add of
     * the attempt would be numbered as that one was. The Where of each comes from the file on disk.
     */
    private static ExportPass.Built asWritten(
            ExportPass.Built built, Map<FindingKey, FindingFileId> ids, ReviewFile onDisk) {
        List<ExportPass.Change> changes = new ArrayList<>();
        for (ExportPass.Change c : built.changes()) {
            if (!c.inserted()) {
                changes.add(c);
                continue;
            }
            FindingFileId given = ids.get(c.key());
            if (given != null) {
                changes.add(new ExportPass.Change(
                        c.key(),
                        given,
                        true,
                        c.status(),
                        c.severity(),
                        c.title(),
                        c.logged(),
                        c.rationale(),
                        c.reopened(),
                        c.moveTo(),
                        c.evidence()));
            }
        }
        Map<FindingKey, FindingFileId> newIds = new LinkedHashMap<>();
        ids.forEach((key, id) -> {
            if (built.newIds().containsKey(key)) {
                newIds.put(key, id);
            }
        });
        return new ExportPass.Built(onDisk, built.applied(), newIds, changes, built.lapsed());
    }

    /** Marks one edit exported by the request's job, if it is still pending. */
    private boolean markExported(ExportRequest request, EditId id) {
        return jdbc.sql("""
                        UPDATE pending_edit SET state = 'EXPORTED', exported_by_job = ?, closed_by = ?, closed_at = ?
                        WHERE id = ? AND state = 'PENDING'
                        """)
                        .param(request.job().value())
                        .param(request.job().value())
                        .param(clock.instant().toString())
                        .param(id.value())
                        .update()
                == 1;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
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

    /** The history scope of an export by {@code request}'s job. */
    private static EventSpec spec(ExportRequest request, Actor actor) {
        return EventSpec.of(actor, EventOperation.EXPORTED).refs(EventRefs.job(request.job()));
    }

    /**
     * Closes lapsed edits as {@code REPLACED} by the export's job, with the reason (W-2), and lapsed proposals the same
     * way (THR-2).
     */
    private void lapse(
            List<ExportResult.Lapsed> lapsed, List<ExportResult.Lapsed> proposals, ExportRequest request, Actor actor) {
        EventSpec spec = EventSpec.of(actor, EventOperation.LAPSED).refs(EventRefs.job(request.job()));
        tx.executeWithoutResult(status -> events.within(spec, history -> {
            String now = clock.instant().toString();
            for (ExportResult.Lapsed l : proposals) {
                jdbc.sql("SELECT finding_key FROM pending_edit WHERE id = ?")
                        .param(l.edit().value())
                        .query((rs, row) -> FindingKey.of(rs.getString(1)))
                        .optional()
                        .ifPresent(finding -> ProposalLapses.lapse(
                                jdbc,
                                history,
                                finding,
                                l.edit(),
                                l.reason().replace("so this edit lapsed", "so this proposal lapsed"),
                                request.job().value(),
                                now));
            }
            for (ExportResult.Lapsed l : lapsed) {
                jdbc.sql("SELECT finding_key FROM pending_edit WHERE id = ?")
                        .param(l.edit().value())
                        .query((rs, row) -> FindingKey.of(rs.getString(1)))
                        .optional()
                        .ifPresent(finding -> history.note(
                                finding,
                                Optional.of(EventOperation.LAPSED),
                                Optional.of(l.reason()),
                                EventRefs.edit(l.edit())));
                jdbc.sql("""
                                UPDATE pending_edit SET state = 'REPLACED', closed_by = ?, closed_at = ?,
                                    closed_reason = ?
                                WHERE id = ? AND state = 'PENDING'
                                """)
                        .param(request.job().value())
                        .param(now)
                        .param(l.reason())
                        .param(l.edit().value())
                        .update();
            }
            return lapsed.size();
        }));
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
            jdbc.sql("""
                            SELECT file_id, status, origin, current_severity, title, file_text_json FROM finding
                            WHERE key = ?
                            """)
                    .param(e.finding().value())
                    .query((rs, row) -> new ExportPass.Subject(
                            e.finding(),
                            Optional.ofNullable(rs.getString("file_id")).flatMap(FindingFileId::parse),
                            FindingStatus.valueOf(rs.getString("status")),
                            rs.getString("origin"),
                            Severity.valueOf(rs.getString("current_severity")),
                            rs.getString("title"),
                            FileText.raised(rs.getString("file_text_json")),
                            FileText.block(rs.getString("file_text_json"))))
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
