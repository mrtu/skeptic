package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.reviewfile.Finding;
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

/** Merges findings from review file and agent submissions per DESIGN §7.7 table. */
public final class FindingMergerImpl implements FindingMerger {
    private static final Pattern WHERE_ENTRY = Pattern.compile("`?([^`:]+\\.java):(?:(\\d+)-(\\d+)|(\\d+))`?");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final UlidGenerator ids;

    public FindingMergerImpl(JdbcClient jdbc, TransactionTemplate tx, UlidGenerator ids) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.ids = ids;
    }

    /** A stored submission and the commits its anchors were checked at, absent on rows from before V3. */
    private record Stored(FindingSubmission submission, Optional<CommitSha> head, Optional<CommitSha> mergeBase) {}

    @Override
    public List<MergedFinding> mergeAndPersist(PrNumber pr, ReviewFileView file, JobId job) {
        return tx.execute(status -> {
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
            for (Finding f : file.findings()) {
                fileFindings.put(f.id(), f);
            }

            Map<FindingFileId, FindingSubmission> submittedFindings = new LinkedHashMap<>();
            for (FindingSubmission s : submissions) {
                submittedFindings.put(s.id(), s);
            }

            List<MergedFinding> results = new ArrayList<>();

            // Process findings in file order
            for (Finding fileFinding : file.findings()) {
                FindingFileId id = fileFinding.id();
                FindingSubmission submission = submittedFindings.get(id);
                FindingKey key = existingKeys.computeIfAbsent(id, unused -> FindingKey.of(ids.next()));

                if (submission != null) {
                    // BOTH: file text wins, submission anchors/flow, check mismatches
                    List<MismatchFlag> mismatches = new ArrayList<>();

                    if (!fileFinding.severity().equals(submission.severity())) {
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
                            fileFinding.severity(), // File wins
                            Optional.of(submission.introduced()),
                            MergeOrigin.BOTH,
                            submission.anchors(), // Submission anchors
                            FlowStatus.SUBMITTED,
                            submission.flow(), // Submission flow
                            mismatches));
                } else {
                    // FILE_ONLY: no anchors yet, flow marked absent
                    // Try to extract introduced from file if marked (future: parse What field)
                    Optional<Introduced> introduced = Optional.empty(); // Unknown from file alone

                    results.add(new MergedFinding(
                            key,
                            id,
                            fileFinding.title(),
                            fileFinding.severity(),
                            introduced, // Unknown
                            MergeOrigin.FILE_ONLY,
                            List.of(), // No anchors
                            FlowStatus.ABSENT,
                            List.of(), // Flow absent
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
            // In the file means OPEN unless the user already decided. Submitted only stays a DRAFT (DESIGN §7.7).
            // The origin column keeps the merge origin, which SqliteFindings reads as FILE or SUBMISSION
            for (MergedFinding merged : results) {
                boolean inFile = merged.origin() != MergeOrigin.NOT_IN_FILE;
                FindingStatus initial = inFile ? FindingStatus.OPEN : FindingStatus.DRAFT;
                jdbc.sql("""
                                INSERT INTO finding (
                                    key, pr_number, file_id, letter, current_severity, title, introduced, origin, status
                                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                                ON CONFLICT (key) DO UPDATE SET
                                    file_id = excluded.file_id,
                                    letter = excluded.letter,
                                    current_severity = excluded.current_severity,
                                    title = excluded.title,
                                    introduced = COALESCE(excluded.introduced, finding.introduced),
                                    origin = excluded.origin,
                                    status = CASE WHEN finding.status = 'DRAFT' THEN excluded.status ELSE finding.status END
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
                        .update();
                Stored submitted = byId.get(merged.fileId());
                if (submitted != null
                        && submitted.head().isPresent()
                        && submitted.mergeBase().isPresent()) {
                    // The submission's anchors and flow, which the sink left alone on a merged finding (F5-1)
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
            }

            // The job's dispositions count from now on: latestDispositions reads merged ones only (F9-4)
            jdbc.sql("UPDATE disposition SET merged = 1 WHERE job_id = ?")
                    .param(job.value())
                    .update();

            return results;
        });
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
