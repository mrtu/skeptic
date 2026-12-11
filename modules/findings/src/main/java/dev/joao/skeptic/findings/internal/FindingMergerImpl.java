package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.anchors.DerivedAnchor;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.LocationResult;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.anchors.WhereAnchors;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.internal.edits.ProposalLapses;
import dev.joao.skeptic.findings.internal.events.EventScope;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Merges findings from review file and agent submissions per DESIGN §7.7 table.
 *
 * <p>With an {@link AnchorService}, a finding only in the file is anchored before the transaction, at the heads the
 * file's metadata names ({@code Reviewed at head}, {@code Base SHA}): from its {@code Where} first, and when that gives
 * nothing, by carrying the anchors it already had to those heads ({@link AnchorService#remapAll}), as a re-review does.
 * A carried anchor that is lost is kept at its old commit with the status {@code LOST}. Git is read outside the
 * transaction, so a diff never holds the app's only database connection (F5-2).
 */
public final class FindingMergerImpl implements FindingMerger {
    /** A longer {@code Where} is not parsed: the grammar recurses per range (wave M2a review, N2-1). */
    static final int MAX_WHERE = 2_000;

    private static final Pattern WHERE_ENTRY = Pattern.compile("`?([^`:]+\\.java):(?:(\\d+)-(\\d+)|(\\d+))`?");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final UlidGenerator ids;
    private final Optional<AnchorService> anchoring;
    private final EventScopes events;

    /** A merger that leaves the anchors of findings only in the file as they are. */
    public FindingMergerImpl(JdbcClient jdbc, TransactionTemplate tx, UlidGenerator ids) {
        this(jdbc, tx, ids, Optional.empty());
    }

    public FindingMergerImpl(
            JdbcClient jdbc, TransactionTemplate tx, UlidGenerator ids, Optional<AnchorService> anchoring) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.ids = ids;
        this.anchoring = anchoring;
        this.events = new EventScopes(jdbc, ids);
    }

    /**
     * An anchor placed for a finding only in the file.
     *
     * @param quotedText the text of its lines, empty for a lost anchor kept at its old commit
     */
    private record Placed(AnchorRows.Stored stored, Optional<String> quotedText) {}

    /** A stored submission and the commits its anchors were checked at, absent on rows from before V3. */
    private record Stored(FindingSubmission submission, Optional<CommitSha> head, Optional<CommitSha> mergeBase) {}

    /** The draft has a pending edit and {@code job} never submitted it (as {@code SqliteFindings} decides it). */
    private boolean isTheUsersOnly(FindingKey draft, JobId job) {
        return Boolean.TRUE.equals(jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM pending_edit WHERE finding_key = ? AND state = 'PENDING')
                            AND NOT EXISTS (SELECT 1 FROM finding_submission WHERE finding_key = ? AND job_id = ?)
                        """)
                .param(draft.value())
                .param(draft.value())
                .param(job.value())
                .query(Boolean.class)
                .single());
    }

    /** Recorded as Skeptic's ({@code SYSTEM}): the caller did not say which job merges. */
    @Override
    public List<MergedFinding> mergeAndPersist(PrNumber pr, ReviewFileView file, JobId job) {
        return mergeAndPersist(pr, file, job, Actor.system(), EventOperation.MERGED);
    }

    @Override
    public List<MergedFinding> mergeAndPersist(
            PrNumber pr, ReviewFileView file, JobId job, Actor actor, EventOperation operation) {
        Map<FindingFileId, List<Placed>> placed = anchorFileOnly(pr, file, job);
        EventRefs refs = EventRefs.job(job);
        if (!file.logEntries().isEmpty()) {
            LogEntry newest = file.logEntries().getFirst();
            refs = refs.withLogEntry(newest.date() + " - " + newest.kind() + " @ " + newest.sha());
        }
        EventSpec spec = EventSpec.of(actor, operation)
                .head(file.metadata().flatMap(FindingMergerImpl::heads).map(Heads::head))
                .refs(refs);
        return tx.execute(status -> events.within(spec, history -> {
            Map<FindingKey, FindingStatus> statusBefore = ProposalLapses.statuses(jdbc, pr);
            List<Stored> stored = jdbc
                    .sql("""
                            SELECT submission_json, head_sha, merge_base FROM finding_submission
                            WHERE job_id = ? ORDER BY position
                            """)
                    .param(job.value())
                    .query((rs, row) -> new Stored(
                            SubmissionJson.decode(rs.getString("submission_json")),
                            Optional.ofNullable(rs.getString("head_sha")).map(CommitSha::of),
                            Optional.ofNullable(rs.getString("merge_base")).map(CommitSha::of)))
                    .list()
                    .stream()
                    .filter(s -> s.submission().id().pr().equals(pr))
                    .toList();
            List<FindingSubmission> submissions =
                    stored.stream().map(Stored::submission).toList();
            Map<FindingFileId, Stored> byId = new LinkedHashMap<>();
            stored.forEach(s -> byId.put(s.submission().id(), s));

            // Load existing keys for this PR, and which of them are live drafts: rows only the sink wrote, which no
            // merge took. One this job didn't submit was left by another job that promoted nothing (F9-1)
            Map<FindingFileId, FindingKey> existingKeys = new LinkedHashMap<>();
            Set<FindingKey> liveDrafts = new HashSet<>();
            jdbc
                    .sql("SELECT file_id, key, origin, status FROM finding WHERE pr_number = ? AND file_id IS NOT NULL")
                    .param(pr.value())
                    .query((rs, rowNum) -> {
                        FindingKey key = FindingKey.of(rs.getString("key"));
                        if (FindingOrigin.SUBMISSION.name().equals(rs.getString("origin"))
                                && FindingStatus.DRAFT.name().equals(rs.getString("status"))) {
                            liveDrafts.add(key);
                        }
                        return FindingFileId.parse(rs.getString("file_id")).map(id -> Map.entry(id, key));
                    })
                    .list()
                    .stream()
                    .flatMap(Optional::stream)
                    .forEach(e -> existingKeys.put(e.getKey(), e.getValue()));

            Map<FindingFileId, Finding> fileFindings = new LinkedHashMap<>();
            Map<FindingFileId, String> wheres = new LinkedHashMap<>();
            for (Finding f : file.findings()) {
                fileFindings.put(f.id(), f);
                f.where().ifPresent(w -> wheres.put(f.id(), w));
            }

            // A live draft the user edited, which this job never submitted, is the user's: a file finding of the same
            // id never takes it over, or its pending edits would be exported onto a finding the user never saw. It
            // gives up the file id, as the submission sink makes it do (wave UXa review F22-1, wave M3b review N19-1)
            for (FindingFileId id : fileFindings.keySet()) {
                FindingKey existing = existingKeys.get(id);
                if (existing != null
                        && liveDrafts.contains(existing)
                        && !byId.containsKey(id)
                        && isTheUsersOnly(existing, job)) {
                    jdbc.sql("UPDATE finding SET file_id = NULL WHERE key = ?")
                            .param(existing.value())
                            .update();
                    existingKeys.remove(id);
                    liveDrafts.remove(existing);
                }
            }

            Map<FindingFileId, FindingSubmission> submittedFindings = new LinkedHashMap<>();
            for (FindingSubmission s : submissions) {
                submittedFindings.put(s.id(), s);
            }

            List<MergedFinding> results = new ArrayList<>();

            // Process findings in file order
            for (Finding fileFinding : file.findings()) {
                FindingFileId id = fileFinding.id();
                // The view reads the Severity line and the log rows together (wave M2b review, N12-3)
                Severity severity = fileFinding.severity();
                FindingSubmission submission = submittedFindings.get(id);
                FindingKey key = existingKeys.computeIfAbsent(id, unused -> FindingKey.of(ids.next()));

                if (submission != null) {
                    // BOTH: file text wins, submission anchors/flow, check mismatches
                    List<MismatchFlag> mismatches = new ArrayList<>();

                    if (severity != submission.severity()) {
                        mismatches.add(MismatchFlag.SEVERITY);
                    }

                    if (!fileFinding.title().equals(submission.title())) {
                        mismatches.add(MismatchFlag.TITLE);
                    }

                    // Check if primary anchor is outside Where range
                    if (isPrimaryAnchorOutsideWhere(fileFinding, submission)) {
                        mismatches.add(MismatchFlag.PRIMARY_ANCHOR_OUTSIDE_WHERE);
                    }

                    results.add(new MergedFinding(
                            key,
                            id,
                            fileFinding.title(), // File wins
                            severity, // File wins
                            Optional.of(submission.introduced()),
                            MergeOrigin.BOTH,
                            submission.anchors(), // Submission anchors
                            FlowStatus.SUBMITTED,
                            submission.flow(), // Submission flow
                            mismatches));
                } else {
                    // FILE_ONLY: anchors placed before the transaction, flow absent, introduced unknown from the
                    // file alone
                    results.add(new MergedFinding(
                            key,
                            id,
                            fileFinding.title(),
                            severity,
                            Optional.empty(),
                            MergeOrigin.FILE_ONLY,
                            inputs(placed.getOrDefault(id, List.of())),
                            FlowStatus.ABSENT,
                            List.of(),
                            List.of()));
                }
            }

            // Process submitted-only findings (preserving submission order)
            for (FindingSubmission submission : submissions) {
                FindingFileId id = submission.id();
                if (!fileFindings.containsKey(id)) {
                    FindingKey key = existingKeys.computeIfAbsent(id, unused -> FindingKey.of(ids.next()));

                    results.add(new MergedFinding(
                            key,
                            id,
                            submission.title(),
                            submission.severity(),
                            Optional.of(submission.introduced()),
                            MergeOrigin.NOT_IN_FILE,
                            submission.anchors(),
                            FlowStatus.SUBMITTED,
                            submission.flow(),
                            List.of()));
                }
            }

            // Upsert by key: a submission's row keeps its anchors and flow (a REPLACE would delete it and cascade).
            // The file decides the status of a finding in it: OPEN or REGRESSED, whatever the store said before, so a
            // finding the user voided and the agent raised again is open (wave M2b review, X-1). Submitted only stays
            // a DRAFT (DESIGN §7.7). The origin column keeps the merge origin, which SqliteFindings reads as FILE or
            // SUBMISSION
            for (MergedFinding merged : results) {
                boolean inFile = merged.origin() != MergeOrigin.NOT_IN_FILE;
                FindingStatus initial = inFile
                        ? Optional.ofNullable(fileFindings.get(merged.fileId()))
                                .map(f -> FileStatuses.status(FileStatuses.inFindings(f)))
                                .orElse(FindingStatus.OPEN)
                        : FindingStatus.DRAFT;
                jdbc.sql("""
                                INSERT INTO finding (
                                    key, pr_number, file_id, letter, current_severity, title, introduced, origin, status,
                                    merged_where
                                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                ON CONFLICT (key) DO UPDATE SET
                                    file_id = excluded.file_id,
                                    letter = excluded.letter,
                                    current_severity = excluded.current_severity,
                                    title = excluded.title,
                                    introduced = COALESCE(excluded.introduced, finding.introduced),
                                    origin = CASE WHEN finding.origin = 'HUMAN' THEN 'HUMAN' ELSE excluded.origin END,
                                    status = CASE
                                        WHEN excluded.origin <> 'NOT_IN_FILE' OR finding.status = 'DRAFT'
                                            THEN excluded.status
                                        ELSE finding.status END,
                                    merged_where = excluded.merged_where
                                """)
                        .param(merged.key().value())
                        .param(pr.value())
                        .param(merged.fileId().toString())
                        .param(merged.fileId().letter().name().substring(0, 1))
                        .param(merged.severity().name())
                        .param(merged.title())
                        .param(merged.introduced().map(Introduced::name).orElse(null))
                        .param(merged.origin().name())
                        .param(initial.name())
                        .param(inFile ? wheres.get(merged.fileId()) : null)
                        .update();
                Finding inTheFile = fileFindings.get(merged.fileId());
                if (inFile && inTheFile != null) {
                    // The text a reopen writes back and a proposal's basis hashes (THR-2)
                    FileText.store(jdbc, merged.key().value(), inTheFile);
                }
                Stored submitted = byId.get(merged.fileId());
                if (submitted != null
                        && submitted.head().isPresent()
                        && submitted.mergeBase().isPresent()) {
                    // The submission's anchors and flow, which the sink left alone on a merged finding (F5-1). Evidence
                    // the user accepted is replaced too, by decision (THR review T2-8): the agent read the code again
                    // at
                    // this head, and evidence anchored at an older one is not carried as if it were current. The
                    // merge's
                    // event keeps the related anchors before and after (FindingSnapshot.related, T1-2), so the timeline
                    // shows what went. A finding the agent does not submit again keeps its anchors, carried
                    AnchorRows.replace(
                            jdbc,
                            merged.key(),
                            submitted.submission(),
                            submitted.head().get(),
                            submitted.mergeBase().get());
                } else if (merged.origin() == MergeOrigin.FILE_ONLY && liveDrafts.contains(merged.key())) {
                    // Another job's live draft: its anchors, flow and introduced were checked at that job's head and
                    // were never promoted, so the finding has only what the file says (F9-1)
                    jdbc.sql("UPDATE finding SET introduced = NULL WHERE key = ?")
                            .param(merged.key().value())
                            .update();
                    jdbc.sql("DELETE FROM finding_anchor WHERE finding_key = ?")
                            .param(merged.key().value())
                            .update();
                    jdbc.sql("DELETE FROM finding_flow WHERE finding_key = ?")
                            .param(merged.key().value())
                            .update();
                }
                List<Placed> anchors = placed.get(merged.fileId());
                if (merged.origin() == MergeOrigin.FILE_ONLY && anchors != null) {
                    AnchorRows.replaceAnchors(
                            jdbc,
                            merged.key(),
                            anchors.stream().map(Placed::stored).toList());
                }
            }

            closeFindingsThatLeft(history, pr, file, fileFindings.keySet());

            // A proposal whose finding this merge closed lapses, a reopen excepted, and a reopen of a finding it
            // opened again lapses too (THR-2). A merge that only changed the finding leaves its proposals stale
            ProposalLapses.afterMerge(jdbc, events, pr, statusBefore, actor, job, ids);

            // The job's dispositions count from now on: latestDispositions reads merged ones only (F9-4)
            jdbc.sql("UPDATE disposition SET merged = 1 WHERE job_id = ?")
                    .param(job.value())
                    .update();

            return results;
        }));
    }

    /**
     * A finding of the PR that is not in the Findings section takes the newest disposition the log gives it, such as
     * {@code FIXED} after a re-review removed it (wave M2b review, X-1). A draft keeps its status, and an id the log
     * never names keeps the one it has.
     */
    private void closeFindingsThatLeft(
            EventScope history, PrNumber pr, ReviewFileView file, Set<FindingFileId> inFindings) {
        List<Map.Entry<FindingKey, FindingFileId>> left = jdbc
                .sql(
                        "SELECT key, file_id FROM finding WHERE pr_number = ? AND file_id IS NOT NULL AND status <> 'DRAFT'")
                .param(pr.value())
                .query((rs, row) -> {
                    FindingKey key = FindingKey.of(rs.getString("key"));
                    return FindingFileId.parse(rs.getString("file_id")).map(id -> Map.entry(key, id));
                })
                .list()
                .stream()
                .flatMap(Optional::stream)
                .filter(e -> !inFindings.contains(e.getValue()))
                .toList();
        for (Map.Entry<FindingKey, FindingFileId> e : left) {
            Optional<Disposition> logged = FileStatuses.latest(file.logEntries(), e.getValue());
            if (logged.isPresent()) {
                jdbc.sql("UPDATE finding SET status = ? WHERE key = ?")
                        .param(FileStatuses.status(logged.get()).name())
                        .param(e.getKey().value())
                        .update();
                history.note(
                        e.getKey(),
                        Optional.empty(),
                        Optional.of("left the Findings section, the review log says " + logged.get()),
                        EventRefs.none());
            }
        }
    }

    /**
     * Anchors for the findings only in the file, keyed by file id, read from git before the transaction. A finding
     * missing from the map keeps the anchors it has. Empty without an anchor service, or when the metadata does not
     * name the head and base as full shas.
     */
    private Map<FindingFileId, List<Placed>> anchorFileOnly(PrNumber pr, ReviewFileView file, JobId job) {
        Optional<Heads> heads = file.metadata().flatMap(FindingMergerImpl::heads);
        if (anchoring.isEmpty() || heads.isEmpty()) {
            return Map.of();
        }
        AnchorService service = anchoring.get();
        Set<String> submitted = new HashSet<>(jdbc.sql("SELECT file_id FROM finding_submission WHERE job_id = ?")
                .param(job.value())
                .query(String.class)
                .list());
        Map<FindingFileId, List<Placed>> placed = new LinkedHashMap<>();
        // Carried in one call, so a diff git cannot compute is tried once, not once per finding (wave UXb review,
        // F24-4). A placeholder keeps each finding's place in the file's order
        Map<FindingFileId, List<Anchor>> toCarry = new LinkedHashMap<>();
        for (Finding finding : file.findings()) {
            if (submitted.contains(finding.id().toString())) {
                continue;
            }
            List<Anchor> had = storedAnchors(pr, finding.id());
            // N2-2: a Where the last merge already anchored is carried, not read again at an older entry's head
            boolean sameWhere = !had.isEmpty()
                    && finding.where().isPresent()
                    && finding.where().equals(mergedWhere(pr, finding.id()));
            List<Placed> derived = sameWhere ? List.of() : derive(service, finding, file, heads.get());
            if (!derived.isEmpty()) {
                placed.put(finding.id(), derived);
            } else if (!had.isEmpty()) {
                placed.put(finding.id(), List.of());
                toCarry.put(finding.id(), had);
            }
        }
        if (!toCarry.isEmpty()) {
            placed.putAll(carry(service, toCarry, heads.get()));
        }
        return placed;
    }

    /**
     * Anchors from the finding's {@code Where}. None when the {@code Where} is too long to parse safely (N2-1), when
     * its log entry's head is unknown, so old line numbers would land on the current head (N2-3), or when git fails
     * (N2-4).
     */
    private static List<Placed> derive(AnchorService service, Finding finding, ReviewFileView file, Heads heads) {
        if (finding.where().map(String::length).orElse(0) > MAX_WHERE) {
            return List.of();
        }
        WhereAnchors where;
        try {
            where = service.anchorFromFile(finding, file, Optional.empty(), heads);
        } catch (InfrastructureException | StackOverflowError gitOrGrammar) {
            return List.of();
        }
        if (where.basis() == WhereAnchors.Basis.ENTRY_NOT_FOUND) {
            return List.of();
        }
        return derived(where);
    }

    /**
     * The findings' anchors carried to {@code heads}, in one call. A git failure the service does not absorb loses
     * them all, kept where they were (N2-4).
     */
    private static Map<FindingFileId, List<Placed>> carry(
            AnchorService service, Map<FindingFileId, List<Anchor>> had, Heads heads) {
        Map<FindingFileId, List<Placed>> out = new LinkedHashMap<>();
        try {
            Map<FindingFileId, List<RemappedAnchor>> remapped = service.remapAll(had, heads);
            had.keySet().forEach(id -> out.put(id, carried(remapped.getOrDefault(id, List.of()))));
        } catch (InfrastructureException git) {
            had.forEach((id, anchors) -> out.put(
                    id,
                    anchors.stream()
                            .map(a -> new Placed(
                                    new AnchorRows.Stored(a, Optional.of(AnchorStatus.LOST)), Optional.empty()))
                            .toList()));
        }
        return out;
    }

    private Optional<String> mergedWhere(PrNumber pr, FindingFileId id) {
        return jdbc.sql("SELECT merged_where FROM finding WHERE pr_number = ? AND file_id = ?")
                .param(pr.value())
                .param(id.toString())
                .query((rs, row) -> Optional.ofNullable(rs.getString("merged_where")))
                .optional()
                .flatMap(w -> w);
    }

    /** The heads the file was reviewed at, when its metadata names both as full shas. */
    private static Optional<Heads> heads(Metadata metadata) {
        try {
            return metadata.baseSha()
                    .map(base -> new Heads(CommitSha.of(metadata.reviewedAtHead()), CommitSha.of(base)));
        } catch (IllegalArgumentException notASha) {
            return Optional.empty();
        }
    }

    /** The anchors {@code Where} placed at the current heads, marked with how they got there. */
    private static List<Placed> derived(WhereAnchors where) {
        List<Placed> out = new ArrayList<>();
        for (LocationResult location : where.locations()) {
            for (LocationResult.Placed p : location.lines()) {
                Optional<AnchorStatus> status = switch (p.placement()) {
                    case MAPPED -> Optional.of(AnchorStatus.MAPPED);
                    case MOVED -> Optional.of(AnchorStatus.MOVED);
                    case AT_HEAD, LOST, PAST_END -> Optional.empty();
                };
                p.anchor().ifPresent(a -> out.add(placed(a, status)));
            }
        }
        return out;
    }

    /** Carried anchors at their new place, and lost ones kept where they were, marked lost. */
    private static List<Placed> carried(List<RemappedAnchor> remapped) {
        List<Placed> out = new ArrayList<>();
        for (RemappedAnchor r : remapped) {
            if (r.after().isPresent()) {
                DerivedAnchor after = r.after().get();
                boolean unmoved =
                        after.anchor().commit().equals(r.before().commit()) && r.status() == AnchorStatus.MAPPED;
                out.add(placed(after, unmoved ? Optional.empty() : Optional.of(r.status())));
            } else {
                out.add(new Placed(
                        new AnchorRows.Stored(r.before(), Optional.of(AnchorStatus.LOST)), Optional.empty()));
            }
        }
        return out;
    }

    private static Placed placed(DerivedAnchor anchor, Optional<AnchorStatus> status) {
        return new Placed(new AnchorRows.Stored(anchor.anchor(), status), Optional.of(anchor.quotedText()));
    }

    /** The anchors a merged finding reports: those placed at the current heads, lost ones left out. */
    private static List<AnchorInput> inputs(List<Placed> placed) {
        List<AnchorInput> out = new ArrayList<>();
        for (Placed p : placed) {
            Anchor a = p.stored().anchor();
            p.quotedText().ifPresent(text -> out.add(new AnchorInput(a.side(), a.path(), a.lines(), text, a.role())));
        }
        return out;
    }

    /** The anchors a finding of the PR already has, unless it is another job's live draft (F9-1). */
    private List<Anchor> storedAnchors(PrNumber pr, FindingFileId id) {
        return jdbc.sql("""
                        SELECT a.commit_sha, a.path, a.side, a.line_start, a.line_end, a.quoted_sha256, a.role,
                            a.derived
                        FROM finding_anchor a JOIN finding f ON f.key = a.finding_key
                        WHERE f.pr_number = ? AND f.file_id = ?
                            AND NOT (f.origin = 'SUBMISSION' AND f.status = 'DRAFT')
                        ORDER BY a.position
                        """)
                .param(pr.value())
                .param(id.toString())
                .query((rs, row) -> new Anchor(
                        CommitSha.of(rs.getString("commit_sha")),
                        RepoPath.of(rs.getString("path")),
                        Side.valueOf(rs.getString("side")),
                        LineRange.of(rs.getInt("line_start"), rs.getInt("line_end")),
                        rs.getString("quoted_sha256"),
                        AnchorRole.valueOf(rs.getString("role")),
                        rs.getBoolean("derived")))
                .list();
    }

    private boolean isPrimaryAnchorOutsideWhere(Finding fileFinding, FindingSubmission submission) {
        if (fileFinding.where().isEmpty()) {
            return false; // No Where, can't check
        }

        String where = fileFinding.where().get();
        List<WhereEntry> entries = parseWhere(where);

        if (entries.isEmpty()) {
            return false; // No parseable entries, don't flag
        }

        // Find primary anchor
        Optional<AnchorInput> primaryAnchor = submission.anchors().stream()
                .filter(a -> a.role() == AnchorRole.PRIMARY)
                .findFirst();

        if (primaryAnchor.isEmpty()) {
            return false; // No primary anchor
        }

        AnchorInput anchor = primaryAnchor.get();
        String anchorPath = anchor.path().value();

        // Check if any Where entry matches
        for (WhereEntry entry : entries) {
            // Path match: exact or suffix match (for bare basename)
            boolean pathMatches = anchorPath.equals(entry.path) || anchorPath.endsWith("/" + entry.path);

            if (pathMatches) {
                // Check line overlap if entry has lines
                if (entry.lines.isEmpty()) {
                    return false; // Path matches, no line restriction
                }

                LineRange entryRange = entry.lines.get();
                if (anchor.lines().overlaps(entryRange)) {
                    return false; // Overlaps, inside Where
                }
            }
        }

        return true; // No matching Where entry
    }

    @SuppressWarnings("StringSplitter") // Simple comma split is fine here
    private List<WhereEntry> parseWhere(String where) {
        List<WhereEntry> entries = new ArrayList<>();

        // Split on comma
        String[] parts = where.split(",");
        for (String part : parts) {
            part = part.trim();
            Matcher m = WHERE_ENTRY.matcher(part);
            if (m.find()) {
                String path = m.group(1);
                if (m.group(2) != null) {
                    // Range: a-b
                    int start = Integer.parseInt(m.group(2));
                    int end = Integer.parseInt(m.group(3));
                    entries.add(new WhereEntry(path, Optional.of(LineRange.of(start, end))));
                } else if (m.group(4) != null) {
                    // Single line
                    int line = Integer.parseInt(m.group(4));
                    entries.add(new WhereEntry(path, Optional.of(LineRange.line(line))));
                } else {
                    entries.add(new WhereEntry(path, Optional.empty()));
                }
            }
        }

        return entries;
    }

    private record WhereEntry(String path, Optional<LineRange> lines) {}
}
