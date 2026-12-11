package dev.joao.skeptic.findings.internal.export;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.internal.FileStatuses;
import dev.joao.skeptic.findings.internal.edits.HumanTextInverse;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import dev.joao.skeptic.reviewfile.edit.InsertedFinding;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.edit.LogRow;
import dev.joao.skeptic.reviewfile.edit.NewFinding;
import dev.joao.skeptic.reviewfile.edit.NewLogEntry;
import dev.joao.skeptic.reviewfile.edit.ReviewFileEditor;
import dev.joao.skeptic.reviewfile.edit.Verdict;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Builds the review file an export writes, from the file as read and the pending edits, through {@code
 * ReviewFileEditor} in its documented order. Pure: it reads no git, no database and no disk.
 */
final class ExportPass {

    private ExportPass() {}

    /**
     * A finding with pending edits, as the store has it.
     *
     * @param raised the {@code Raised} date the review file last gave it, which a reopen writes back
     * @param block the finding's block as the review file last had it, which a reopen writes back as it is (FIX-34).
     *     Empty for a finding stored before: a reopen then writes its fields
     */
    record Subject(
            FindingKey key,
            Optional<FindingFileId> fileId,
            FindingStatus status,
            String origin,
            Severity severity,
            String title,
            Optional<LocalDate> raised,
            Optional<String> block) {
        Subject(
                FindingKey key,
                Optional<FindingFileId> fileId,
                FindingStatus status,
                String origin,
                Severity severity,
                String title,
                Optional<LocalDate> raised) {
            this(key, fileId, status, origin, severity, title, raised, Optional.empty());
        }

        Subject(
                FindingKey key,
                Optional<FindingFileId> fileId,
                FindingStatus status,
                String origin,
                Severity severity,
                String title) {
            this(key, fileId, status, origin, severity, title, Optional.empty(), Optional.empty());
        }

        boolean inFile() {
            return fileId.isPresent() && (status == FindingStatus.OPEN || status == FindingStatus.REGRESSED);
        }

        boolean closed() {
            return fileId.isPresent()
                    && (status == FindingStatus.FIXED
                            || status == FindingStatus.NOT_RELEVANT
                            || status == FindingStatus.VOIDED);
        }
    }

    /**
     * What the export changes in the store for one finding.
     *
     * @param fileId the finding's id in the written file
     * @param inserted whether the export gave it that id
     * @param logged the disposition and rationale its log row records
     */
    record Change(
            FindingKey key,
            FindingFileId fileId,
            boolean inserted,
            FindingStatus status,
            Severity severity,
            String title,
            Disposition logged,
            String rationale,
            boolean reopened,
            Optional<Anchor> moveTo,
            List<Anchor> evidence) {
        Change {
            evidence = List.copyOf(evidence);
        }

        /** A change that moves no anchor and reopens nothing. */
        Change(
                FindingKey key,
                FindingFileId fileId,
                boolean inserted,
                FindingStatus status,
                Severity severity,
                String title,
                Disposition logged,
                String rationale) {
            this(key, fileId, inserted, status, severity, title, logged, rationale, false, Optional.empty(), List.of());
        }
    }

    sealed interface Outcome {}

    /**
     * The edited file, and what it means for the store.
     *
     * @param lapsed pending edits the export closes without writing them: a void of a finding it reopens (THR review
     *     T2-6)
     */
    record Built(
            ReviewFile file,
            List<EditId> applied,
            Map<FindingKey, FindingFileId> newIds,
            List<Change> changes,
            List<ExportResult.Lapsed> lapsed)
            implements Outcome {
        Built {
            applied = List.copyOf(applied);
            changes = List.copyOf(changes);
            lapsed = List.copyOf(lapsed);
        }

        Built(ReviewFile file, List<EditId> applied, Map<FindingKey, FindingFileId> newIds, List<Change> changes) {
            this(file, applied, newIds, changes, List.of());
        }
    }

    /** No edit can be written now. */
    record Nothing(int waiting) implements Outcome {}

    record Refused(List<String> reasons) implements Outcome {}

    /** The edits of one finding, folded: the latest of each kind. */
    private record Folded(
            Subject subject,
            List<EditId> ids,
            Optional<EditPayload.Add> add,
            Optional<EditPayload.Accept> accept,
            Optional<EditPayload.VoidFinding> voided,
            Optional<EditPayload.SeverityChange> severity,
            Optional<EditPayload.Text> text,
            Optional<EditPayload.Text> anchor,
            Optional<EditPayload.Accept> reopen,
            Optional<EditId> voidEdit) {

        Folded(Subject subject) {
            this(
                    subject,
                    List.of(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty());
        }

        Severity effectiveSeverity() {
            return severity.map(EditPayload.SeverityChange::to).orElse(subject.severity());
        }

        boolean exportable() {
            return subject.inFile()
                    || (subject.status() == FindingStatus.DRAFT && (add.isPresent() || accept.isPresent()))
                    || reopening();
        }

        /** A closed finding the export writes back under its own id (THR-2). */
        boolean reopening() {
            return subject.closed() && reopen.isPresent();
        }

        /** The {@code Where} the export writes: an anchor edit's, else a text edit's. */
        Optional<String> where() {
            return anchor.flatMap(EditPayload.Text::where).or(() -> text.flatMap(EditPayload.Text::where));
        }

        Optional<Anchor> moveTo() {
            return anchor.flatMap(EditPayload.Text::primary);
        }

        List<Anchor> evidence() {
            return text.map(EditPayload.Text::anchors).orElse(List.of());
        }
    }

    /**
     * The edits of findings the file has closed (wave M2b review, W-2): the Findings section no longer has their id,
     * and either the log's newest row for it closes it (Fixed, Not relevant, Voided) or the store has it closed, as
     * the merge of a later review's whole, linting file left it, or the file names it in no row at all (F16-3). An id
     * missing from the Findings section whose newest row keeps it open closes nothing: the export refuses instead
     * (F13-1). Drafts are never closed by the file. Only for a
     * file that lints as it is.
     */
    static List<ExportResult.Lapsed> lapsed(
            ReviewFile file, List<PendingEdit> pending, Map<FindingKey, Subject> subjects) {
        Set<FindingFileId> inFindings = new HashSet<>();
        for (Block b : file.blocks()) {
            if (b instanceof FindingBlock fb) {
                inFindings.add(fb.id());
            }
        }
        List<LogEntry> log = file.buildView().logEntries();
        List<ExportResult.Lapsed> out = new ArrayList<>();
        // A finding with a reopen pending keeps its other edits: the reopen writes them back with it (THR-2)
        Set<FindingKey> reopening = new HashSet<>();
        for (PendingEdit e : pending) {
            if (e.kind() == EditKind.REOPEN) {
                reopening.add(e.finding());
            }
        }
        for (PendingEdit e : pending) {
            Subject s = subjects.get(e.finding());
            if (s == null || s.status() == FindingStatus.DRAFT || s.fileId().isEmpty()) {
                continue;
            }
            FindingFileId id = s.fileId().get();
            if (e.kind() != EditKind.REOPEN && reopening.contains(e.finding()) && !inFindings.contains(id)) {
                continue;
            }
            if (e.kind() == EditKind.REOPEN) {
                // A reopen is what a closed finding takes: it lapses only once the file has it open again
                if (inFindings.contains(id)) {
                    out.add(new ExportResult.Lapsed(
                            e.id(),
                            id + " is open again in the Findings section of the review file, so this reopen"
                                    + " lapsed"));
                }
                continue;
            }
            if (inFindings.contains(id)) {
                continue;
            }
            Optional<Disposition> newest = FileStatuses.latest(log, id);
            // Only a row that keeps the id open makes the file contradict itself, so the export refuses. A file that
            // names the id nowhere (a fresh initial review in its place) closed it all the same (wave M3 review,
            // F16-3)
            boolean logKeepsOpen = newest.filter(Disposition::keepsFindingOpen).isPresent();
            if (logKeepsOpen && s.inFile()) {
                continue;
            }
            String logged = newest.map(d -> " (" + d.label() + " in the review log)")
                    .orElse(" and its review log names it nowhere");
            out.add(new ExportResult.Lapsed(
                    e.id(),
                    id + " is no longer in the Findings section of the review file" + logged
                            + ", so this edit lapsed"));
        }
        return out;
    }

    static Outcome build(
            ReviewFile file,
            List<PendingEdit> pending,
            Map<FindingKey, Subject> subjects,
            LocalDate today,
            LogEntryKind kind) {
        Map<FindingKey, Folded> byKey = new LinkedHashMap<>();
        int waiting = 0;
        for (PendingEdit e : pending) {
            Subject s = subjects.get(e.finding());
            if (s == null) {
                waiting++;
                continue;
            }
            Folded f = byKey.getOrDefault(e.finding(), new Folded(s));
            List<EditId> ids = new ArrayList<>(f.ids());
            ids.add(e.id());
            byKey.put(e.finding(), fold(f, ids, e));
        }
        List<Folded> exportable = new ArrayList<>();
        for (Folded f : byKey.values()) {
            if (f.exportable()) {
                exportable.add(f);
            } else {
                waiting += f.ids().size();
            }
        }
        if (exportable.isEmpty()) {
            return new Nothing(waiting);
        }

        ReviewFileView view = file.buildView();
        List<String> problems = new ArrayList<>();
        Optional<Metadata> metadata = view.metadata();
        if (metadata.isEmpty()) {
            return new Refused(List.of("the review file has no readable metadata table"));
        }

        Map<FindingFileId, FindingBlock> blocks = new LinkedHashMap<>();
        for (Block b : file.blocks()) {
            if (b instanceof FindingBlock fb) {
                blocks.put(fb.id(), fb);
            }
        }
        for (Folded f : exportable) {
            Optional<FindingFileId> id = f.subject().fileId();
            if (f.subject().inFile() && id.isPresent() && !blocks.containsKey(id.get())) {
                problems.add(id.get() + " is no longer in the Findings section of the review file: undo its edits");
            }
        }
        if (!problems.isEmpty()) {
            return new Refused(problems);
        }

        // 1. Text and anchor edits of findings in the file, unless they are voided
        ReviewFile edited = file;
        for (Folded f : exportable) {
            if (!f.subject().inFile()
                    || f.voided().isPresent()
                    || (f.text().isEmpty() && f.anchor().isEmpty())) {
                continue;
            }
            Optional<EditPayload.Text> t = f.text();
            Map<String, String> fields = new LinkedHashMap<>();
            f.where().ifPresent(v -> fields.put("Where", v));
            t.flatMap(EditPayload.Text::what).ifPresent(v -> fields.put("What", v));
            t.flatMap(EditPayload.Text::failure).ifPresent(v -> fields.put("Failure", v));
            t.flatMap(EditPayload.Text::rule).ifPresent(v -> fields.put("Rule", v));
            Optional<String> title = t.flatMap(EditPayload.Text::title);
            if (fields.isEmpty() && title.isEmpty()) {
                continue;
            }
            edited = apply(
                    FieldEditor.replace(edited, f.subject().fileId().orElseThrow(), title, fields), edited, problems);
        }

        // 2a. Reopened findings, written back under their own ids (THR-2): inserted as a new finding would be, in the
        // section of their severity, then given back the id the log already knows
        for (Folded f : exportable) {
            if (f.reopening()) {
                edited = reopen(edited, f, today, problems);
            }
        }

        // 2b. Added and accepted findings, with the next free id for their letter, in the order the user made them
        Map<FindingKey, FindingFileId> newIds = new LinkedHashMap<>();
        for (Folded f : exportable) {
            if (f.subject().inFile() || f.reopening()) {
                continue;
            }
            Optional<NewFinding> finding = newFinding(f, today, problems);
            if (finding.isEmpty()) {
                continue;
            }
            EditResult<InsertedFinding> inserted = ReviewFileEditor.insertFinding(edited, finding.get());
            if (inserted instanceof EditResult.Applied<InsertedFinding>(InsertedFinding value)) {
                edited = value.file();
                newIds.put(f.subject().key(), value.id());
            } else {
                problems.addAll(inserted.reasons());
            }
        }

        // 3. Voided findings leave the Findings section (R024)
        for (Folded f : exportable) {
            if (f.subject().inFile() && f.voided().isPresent()) {
                edited = apply(
                        ReviewFileEditor.removeFinding(
                                edited, f.subject().fileId().orElseThrow()),
                        edited,
                        problems);
            }
        }
        if (!problems.isEmpty()) {
            return new Refused(problems);
        }

        // 4. One log entry, with a row for every id in the file (R022)
        Map<FindingFileId, Folded> byId = new LinkedHashMap<>();
        for (Folded f : exportable) {
            Optional<FindingFileId> id = f.subject().inFile() || f.reopening()
                    ? f.subject().fileId()
                    : Optional.ofNullable(newIds.get(f.subject().key()));
            id.ifPresent(i -> byId.put(i, f));
        }
        Map<FindingFileId, Finding> inFindings = new LinkedHashMap<>();
        view.findings().forEach(f -> inFindings.put(f.id(), f));

        List<LogRow> rows = new ArrayList<>();
        List<Change> changes = new ArrayList<>();
        for (FindingFileId id : ReviewFileEditor.idsNeedingRows(edited)) {
            Folded f = byId.get(id);
            if (f == null) {
                Optional<Disposition> unchanged = inFindings.containsKey(id)
                        ? Optional.of(FileStatuses.inFindings(inFindings.get(id)))
                        : FileStatuses.latest(view.logEntries(), id);
                if (unchanged.isEmpty()) {
                    problems.add("no earlier disposition for " + id + " to carry into the new log entry");
                    continue;
                }
                rows.add(LogRow.of(id, unchanged.get(), "No change in this pass"));
                continue;
            }
            boolean inserted = newIds.containsKey(f.subject().key());
            String title = f.text()
                    .flatMap(EditPayload.Text::title)
                    .or(() -> f.add().map(a -> a.finding().text().title()))
                    .or(() -> f.accept().map(a -> a.text().title()))
                    .or(() -> f.reopen().map(a -> a.text().title()).filter(t -> !t.isBlank()))
                    .orElse(f.subject().title());
            if (f.reopening()) {
                String rationale = "Reopened by the reviewer: "
                        + oneCell(f.reopen().orElseThrow().reopens().orElseThrow());
                boolean changesSeverity = f.effectiveSeverity() != f.subject().severity();
                rows.add(
                        changesSeverity
                                ? LogRow.severityChange(id, Disposition.OPEN, f.effectiveSeverity(), rationale)
                                : LogRow.of(id, Disposition.OPEN, rationale));
                changes.add(new Change(
                        f.subject().key(),
                        id,
                        false,
                        FindingStatus.OPEN,
                        f.effectiveSeverity(),
                        title,
                        Disposition.OPEN,
                        rationale,
                        true,
                        f.moveTo(),
                        f.evidence()));
                continue;
            }
            if (f.voided().isPresent()) {
                String rationale =
                        "Voided by the reviewer: " + oneCell(f.voided().get().reason());
                rows.add(LogRow.of(id, Disposition.VOIDED, rationale));
                changes.add(new Change(
                        f.subject().key(),
                        id,
                        false,
                        FindingStatus.VOIDED,
                        f.subject().severity(),
                        title,
                        Disposition.VOIDED,
                        rationale));
                continue;
            }
            if (inserted) {
                String rationale = f.add().isPresent()
                        ? "Raised by the reviewer in Skeptic"
                        : "Accepted by the reviewer from the agent's draft";
                rows.add(LogRow.of(id, Disposition.OPEN, rationale));
                changes.add(new Change(
                        f.subject().key(),
                        id,
                        true,
                        FindingStatus.OPEN,
                        f.effectiveSeverity(),
                        title,
                        Disposition.OPEN,
                        rationale,
                        false,
                        f.moveTo(),
                        f.evidence()));
                continue;
            }
            Finding inFile = inFindings.get(id);
            FindingBlock block = blocks.get(id);
            if (inFile == null || block == null) {
                problems.add(id + " is no longer in the Findings section of the review file: undo its edits");
                continue;
            }
            Disposition disposition = FileStatuses.inFindings(inFile);
            // As the view reads it, from the Severity line and the newer log rows (N12-3)
            Severity current = inFile.severity();
            boolean changesSeverity = f.severity().isPresent() && f.effectiveSeverity() != current;
            String rationale = f.text().isPresent()
                    ? "Text edited by the reviewer"
                    : f.anchor().isPresent() ? "Moved by the reviewer" : "Changed by the reviewer";
            rows.add(
                    changesSeverity
                            ? LogRow.severityChange(id, disposition, f.effectiveSeverity(), rationale)
                            : LogRow.of(id, disposition, rationale));
            changes.add(new Change(
                    f.subject().key(),
                    id,
                    false,
                    disposition == Disposition.REGRESSED ? FindingStatus.REGRESSED : FindingStatus.OPEN,
                    changesSeverity ? f.effectiveSeverity() : current,
                    title,
                    disposition,
                    rationale,
                    false,
                    f.moveTo(),
                    f.evidence()));
        }

        Optional<CommitSha> head = sha(metadata.get().reviewedAtHead());
        Optional<Verdict> verdict = metadata.get().verdict().flatMap(ExportPass::verdict);
        Optional<LocalDate> skill = metadata.get()
                .skillVersion()
                .or(() -> view.logEntries().stream().findFirst().map(LogEntry::skillVersion));
        if (head.isEmpty()) {
            problems.add("the metadata has no full Reviewed at head sha");
        }
        if (verdict.isEmpty()) {
            problems.add("the metadata Verdict is not one of Approve, Request Changes, Needs Discussion");
        }
        if (skill.isEmpty()) {
            problems.add("the metadata has no Skill version");
        }
        if (!problems.isEmpty() || head.isEmpty() || verdict.isEmpty() || skill.isEmpty()) {
            return new Refused(problems);
        }
        // Entries are newest first (R021): a pass is never dated before the newest one
        LocalDate date = view.logEntries().stream()
                .map(LogEntry::date)
                .filter(d -> d.isAfter(today))
                .findFirst()
                .orElse(today);
        NewLogEntry entry =
                new NewLogEntry(date, kind, head.get(), skill.get(), verdict.get(), opening(exportable, newIds), rows);
        EditResult<ReviewFile> logged = ReviewFileEditor.appendLogEntry(edited, entry);
        if (!(logged instanceof EditResult.Applied<ReviewFile>(ReviewFile done))) {
            return new Refused(logged.reasons());
        }
        // A void of a finding this export reopens is not written: it lapses (THR review T2-6)
        List<ExportResult.Lapsed> lapsed = new ArrayList<>();
        for (Folded f : exportable) {
            if (f.reopening() && f.voidEdit().isPresent()) {
                lapsed.add(new ExportResult.Lapsed(
                        f.voidEdit().get(),
                        f.subject().fileId().orElseThrow() + " is reopened by this export, so this void lapsed"));
            }
        }
        Set<EditId> notApplied = new HashSet<>();
        lapsed.forEach(l -> notApplied.add(l.edit()));
        List<EditId> applied = exportable.stream()
                .flatMap(f -> f.ids().stream())
                .filter(id -> !notApplied.contains(id))
                .sorted((a, b) -> a.value().compareTo(b.value()))
                .toList();
        return new Built(done, applied, newIds, changes, lapsed);
    }

    private static Folded fold(Folded f, List<EditId> ids, PendingEdit edit) {
        Optional<EditPayload.Add> add = f.add();
        Optional<EditPayload.Accept> accept = f.accept();
        Optional<EditPayload.VoidFinding> voided = f.voided();
        Optional<EditPayload.SeverityChange> severity = f.severity();
        Optional<EditPayload.Text> text = f.text();
        Optional<EditPayload.Text> anchor = f.anchor();
        Optional<EditPayload.Accept> reopen = f.reopen();
        Optional<EditId> voidEdit = f.voidEdit();
        switch (edit.payload()) {
            case EditPayload.Add a -> add = Optional.of(a);
            case EditPayload.Accept a when a.reopens().isPresent() -> reopen = Optional.of(a);
            case EditPayload.Accept a -> accept = Optional.of(a);
            case EditPayload.VoidFinding v -> {
                voided = Optional.of(v);
                voidEdit = Optional.of(edit.id());
            }
            case EditPayload.SeverityChange c -> severity = Optional.of(c);
            case EditPayload.Text t
            when t.kind() == EditKind.ANCHOR ->
                anchor = Optional.of(f.anchor().map(t::over).orElse(t));
            case EditPayload.Text t -> text = Optional.of(f.text().map(t::over).orElse(t));
        }
        return new Folded(f.subject(), ids, add, accept, voided, severity, text, anchor, reopen, voidEdit);
    }

    /**
     * Writes a closed finding back into the Findings section under its own id (THR-2): its block as the review file
     * last had it, kept as it is, else a block written from the reopen's text. It goes under the section of the id's
     * letter, which an id keeps for life (R014), whatever its severity now (THR review T2-1). Then its text and anchor
     * edits are applied to it. Text the user did not type passes {@link HumanTextInverse}'s checks first (T2-3, X-2).
     * {@code Status: Open}, and the log row says "Reopened by the reviewer".
     */
    private static ReviewFile reopen(ReviewFile file, Folded f, LocalDate today, List<String> problems) {
        FindingFileId id = f.subject().fileId().orElseThrow();
        Set<String> known = new HashSet<>();
        ReviewFileEditor.idsNeedingRows(file).forEach(i -> known.add(i.toString()));
        known.add(id.toString());
        Optional<String> stored = f.subject().block();
        String block;
        if (stored.isPresent()) {
            List<String> wrong = HumanTextInverse.checkBlock(id.pr(), stored.get(), known);
            if (!wrong.isEmpty()) {
                wrong.forEach(w -> problems.add("the reopened " + id + "'s text as the file had it: " + w));
                return file;
            }
            block = stored.get();
        } else {
            FindingText t = f.reopen().orElseThrow().text();
            List<String> wrong = HumanTextInverse.checkReopen(id.pr(), t, known);
            if (!wrong.isEmpty()) {
                wrong.forEach(w -> problems.add("the reopened " + id + "'s stored text: " + w));
                return file;
            }
            NewFinding finding = new NewFinding(
                    id.letter(),
                    t.title().isBlank() ? f.subject().title() : t.title(),
                    t.where(),
                    f.subject().raised().orElse(today),
                    t.what(),
                    t.failure(),
                    t.rule());
            EditResult<String> rendered = ReviewFileEditor.findingBlock(id, finding);
            if (!(rendered instanceof EditResult.Applied<String>(String text))) {
                problems.addAll(rendered.reasons());
                return file;
            }
            block = text;
        }
        EditResult<ReviewFile> inserted = ReviewFileEditor.reinsertFinding(file, id, block);
        if (!(inserted instanceof EditResult.Applied<ReviewFile>(ReviewFile reopened))) {
            problems.addAll(inserted.reasons());
            return file;
        }
        Optional<EditPayload.Text> edit = f.text();
        Map<String, String> fields = new LinkedHashMap<>();
        f.where().ifPresent(v -> fields.put("Where", v));
        edit.flatMap(EditPayload.Text::what).ifPresent(v -> fields.put("What", v));
        edit.flatMap(EditPayload.Text::failure).ifPresent(v -> fields.put("Failure", v));
        edit.flatMap(EditPayload.Text::rule).ifPresent(v -> fields.put("Rule", v));
        Optional<String> title = edit.flatMap(EditPayload.Text::title);
        if (fields.isEmpty() && title.isEmpty()) {
            return reopened;
        }
        return apply(FieldEditor.replace(reopened, id, title, fields), file, problems);
    }

    /** The finding an added or accepted draft is written as, its text edits applied. */
    private static Optional<NewFinding> newFinding(Folded f, LocalDate today, List<String> problems) {
        Optional<FindingText> base =
                f.add().map(a -> a.finding().text()).or(() -> f.accept().map(EditPayload.Accept::text));
        if (base.isEmpty()) {
            problems.add("finding " + f.subject().key() + " has nothing to write");
            return Optional.empty();
        }
        FindingText t = base.get();
        Optional<EditPayload.Text> edit = f.text();
        return Optional.of(new NewFinding(
                f.effectiveSeverity(),
                edit.flatMap(EditPayload.Text::title).orElse(t.title()),
                f.where().orElse(t.where()),
                today,
                edit.flatMap(EditPayload.Text::what).orElse(t.what()),
                edit.flatMap(EditPayload.Text::failure).or(t::failure),
                edit.flatMap(EditPayload.Text::rule).orElse(t.rule())));
    }

    private static ReviewFile apply(EditResult<ReviewFile> result, ReviewFile before, List<String> problems) {
        if (result instanceof EditResult.Applied<ReviewFile>(ReviewFile value)) {
            return value;
        }
        problems.addAll(result.reasons());
        return before;
    }

    private static Optional<CommitSha> sha(String text) {
        try {
            return Optional.of(CommitSha.of(text.replace("`", "").strip()));
        } catch (IllegalArgumentException notASha) {
            return Optional.empty();
        }
    }

    private static Optional<Verdict> verdict(String text) {
        String flat = text.replace("*", "").replace("`", "").strip();
        return Arrays.stream(Verdict.values())
                .filter(v -> v.label().equals(flat))
                .findFirst();
    }

    /** A table cell: one line, no {@code |}. */
    private static String oneCell(String text) {
        return text.replace('|', '/').strip();
    }

    private static String opening(List<Folded> exportable, Map<FindingKey, FindingFileId> newIds) {
        long added = exportable.stream()
                .filter(f ->
                        f.add().isPresent() && newIds.containsKey(f.subject().key()))
                .count();
        long accepted = exportable.stream()
                .filter(f ->
                        f.accept().isPresent() && newIds.containsKey(f.subject().key()))
                .count();
        long voided = exportable.stream()
                .filter(f -> f.subject().inFile() && f.voided().isPresent())
                .count();
        long severity = exportable.stream()
                .filter(f -> f.subject().inFile()
                        && f.voided().isEmpty()
                        && f.severity().isPresent())
                .count();
        long text = exportable.stream()
                .filter(f ->
                        f.subject().inFile() && f.voided().isEmpty() && f.text().isPresent())
                .count();
        long moved = exportable.stream()
                .filter(f -> f.subject().inFile()
                        && f.voided().isEmpty()
                        && f.anchor().isPresent())
                .count();
        long reopened = exportable.stream().filter(Folded::reopening).count();
        List<String> parts = new ArrayList<>();
        part(parts, added, "finding added", "findings added");
        part(parts, accepted, "draft accepted", "drafts accepted");
        part(parts, voided, "finding voided", "findings voided");
        part(parts, severity, "severity changed", "severities changed");
        part(parts, text, "finding's text edited", "findings' text edited");
        part(parts, moved, "finding moved", "findings moved");
        part(parts, reopened, "finding reopened", "findings reopened");

        return "Edits the reviewer made in Skeptic: " + String.join(", ", parts)
                + ". No code was reviewed in this pass.";
    }

    private static void part(List<String> parts, long n, String one, String many) {
        if (n > 0) {
            parts.add(n + " " + (n == 1 ? one : many));
        }
    }
}
