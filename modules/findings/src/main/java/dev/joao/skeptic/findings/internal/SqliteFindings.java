package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.internal.events.EventScope;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SQLite implementation of {@link SubmissionSink} and {@link FindingQuery}. Validates submissions
 * against git and stores them with surrogate keys.
 */
public final class SqliteFindings implements SubmissionSink, FindingQuery {
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final GitObjects git;
    private final DiffSource diffs;
    private final UlidGenerator ids;
    private final EventScopes events;

    /** @param diffs read through a small cache: a review checks many submissions against one (base, head) */
    public SqliteFindings(
            JdbcClient jdbc, TransactionTemplate tx, GitObjects git, DiffSource diffs, UlidGenerator ids) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.git = git;
        this.diffs = new CachedDiffs(diffs);
        this.ids = ids;
        this.events = new EventScopes(jdbc, ids);
    }

    /**
     * Checks the submission against git first, outside any transaction: the store shares the app's only database
     * connection, so a {@code git diff} must never hold it (F5-2). Then stores it in one short transaction.
     */
    @Override
    public SubmissionResult submitFinding(ReviewScope scope, FindingSubmission s) {
        List<String> errors = new ArrayList<>();

        if (!s.id().pr().equals(scope.pr())) {
            errors.add("finding id " + s.id() + " is not for PR " + scope.pr());
        }

        if (s.title().isBlank()) {
            errors.add("title is blank");
        }

        long primaries =
                s.anchors().stream().filter(a -> a.role() == AnchorRole.PRIMARY).count();
        if (primaries != 1) {
            errors.add("exactly one primary anchor is required, found " + primaries);
        }

        PrDiff diff = diffs.diff(scope.base(), scope.head());

        for (AnchorInput a : s.anchors()) {
            checkAnchor(scope, diff, a, errors);
            if (a.role() == AnchorRole.PRIMARY
                    && s.introduced() != dev.joao.skeptic.core.model.Introduced.PRE_EXISTING
                    && !touchesDiff(diff, a)) {
                errors.add("primary anchor " + a.path() + ":" + a.lines()
                        + " is outside the diff. Mark the finding pre-existing or anchor it on a changed line");
            }
        }

        if (!errors.isEmpty()) {
            return new SubmissionResult.Rejected(errors);
        }
        CommitSha mergeBase = diff.mergeBase();
        EventSpec spec = EventSpec.of(Actor.reviewJob(scope.job()), EventOperation.MERGED)
                .head(scope.head())
                .refs(EventRefs.job(scope.job()));
        return tx.execute(status -> events.within(spec, history -> store(history, scope, s, mergeBase)));
    }

    /** Stores a checked submission. Runs in the transaction and reads no git. */
    private SubmissionResult store(EventScope history, ReviewScope scope, FindingSubmission s, CommitSha mergeBase) {
        boolean submittedBefore = jdbc.sql("SELECT COUNT(*) FROM finding_submission WHERE job_id = ? AND file_id = ?")
                        .param(scope.job().value())
                        .param(s.id().toString())
                        .query(Integer.class)
                        .single()
                > 0;
        if (!submittedBefore) {
            int submitted = jdbc.sql("SELECT COUNT(*) FROM finding_submission WHERE job_id = ?")
                    .param(scope.job().value())
                    .query(Integer.class)
                    .single();
            if (submitted >= MAX_FINDINGS_PER_JOB) {
                return new SubmissionResult.Rejected(List.of("this job already submitted " + MAX_FINDINGS_PER_JOB
                        + " findings, the most one review may. Resubmit an existing id to change it"));
            }
        }

        // One finding per file id per PR (DESIGN D8): a resubmission, or a finding of an earlier review that this
        // job submits again, keeps its key, origin and status
        Optional<Existing> existing = jdbc.sql(
                        "SELECT key, origin, status FROM finding WHERE pr_number = ? AND file_id = ?")
                .params(scope.pr().value(), s.id().toString())
                .query((rs, rowNum) -> new Existing(
                        FindingKey.of(rs.getString("key")), rs.getString("origin"), rs.getString("status")))
                .optional();
        if (existing.isPresent()
                && existing.get().isLiveDraft()
                && isTheUsersOnly(existing.get().key(), scope.job())) {
            // A draft another job wrote and the user edited is theirs: this job's finding never takes it over, or the
            // accept would sit on text the user never saw. It gives up the file id, which an export never needs for
            // a draft (wave M3b review, N19-1)
            jdbc.sql("UPDATE finding SET file_id = NULL WHERE key = ?")
                    .param(existing.get().key().value())
                    .update();
            history.note(
                    existing.get().key(),
                    Optional.empty(),
                    Optional.of("gave up its id to the agent's new draft of " + s.id()),
                    EventRefs.none());
            existing = Optional.empty();
        }

        FindingKey key = existing.map(Existing::key).orElseGet(() -> FindingKey.of(ids.next()));
        if (existing.isPresent()) {
            history.note(
                    key,
                    Optional.empty(),
                    Optional.of(
                            existing.get().isLiveDraft()
                                    ? "the agent submitted the draft again"
                                    : "the agent submitted it again, for the merge of its review"),
                    EventRefs.none());
        }

        if (existing.isEmpty()) {
            jdbc.sql(
                            "INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, introduced, origin, status) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(
                            key.value(),
                            scope.pr().value(),
                            s.id().toString(),
                            s.id().letter().name().substring(0, 1),
                            s.severity().name(),
                            s.title(),
                            s.introduced().name(),
                            FindingOrigin.SUBMISSION.name(),
                            FindingStatus.DRAFT.name())
                    .update();
            AnchorRows.replace(jdbc, key, s, scope.head(), mergeBase);
        } else if (existing.get().isLiveDraft()) {
            jdbc.sql("UPDATE finding SET current_severity = ?, title = ?, introduced = ? WHERE key = ?")
                    .params(s.severity().name(), s.title(), s.introduced().name(), key.value())
                    .update();
            AnchorRows.replace(jdbc, key, s, scope.head(), mergeBase);
        }
        // Otherwise a review merged this finding: it changes only when this job's review file is promoted and merged
        // (F5-1). Until then the submission is only recorded below

        jdbc.sql("""
                        INSERT INTO finding_submission (job_id, file_id, position, finding_key, submission_json,
                            head_sha, merge_base)
                        VALUES (?, ?, (SELECT COALESCE(MAX(position), 0) + 1 FROM finding_submission WHERE job_id = ?),
                            ?, ?, ?, ?)
                        ON CONFLICT (job_id, file_id) DO UPDATE SET
                            finding_key = excluded.finding_key,
                            submission_json = excluded.submission_json,
                            head_sha = excluded.head_sha,
                            merge_base = excluded.merge_base
                        """)
                .param(scope.job().value())
                .param(s.id().toString())
                .param(scope.job().value())
                .param(key.value())
                .param(SubmissionJson.encode(s))
                .param(scope.head().hex())
                .param(mergeBase.hex())
                .update();
        // A job that submits is live again, after a discard too (a resume): its submissions hold their drafts (F11-2)
        jdbc.sql("UPDATE finding_submission SET discarded = 0 WHERE job_id = ? AND discarded = 1")
                .param(scope.job().value())
                .update();

        return new SubmissionResult.Accepted(key.value());
    }

    /** The draft has a pending edit and this job never submitted it. */
    private boolean isTheUsersOnly(FindingKey draft, JobId job) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM pending_edit WHERE finding_key = ? AND state = 'PENDING')
                            AND NOT EXISTS (SELECT 1 FROM finding_submission WHERE finding_key = ? AND job_id = ?)
                        """)
                .param(draft.value())
                .param(draft.value())
                .param(job.value())
                .query(Boolean.class)
                .single();
    }

    /** A finding the PR already has for a submitted id. */
    private record Existing(FindingKey key, String origin, String status) {
        /** Only the sink wrote it, and no merge has: a draft the agent may still reshape live. */
        boolean isLiveDraft() {
            return origin.equals(FindingOrigin.SUBMISSION.name()) && status.equals(FindingStatus.DRAFT.name());
        }
    }

    @Override
    public int discardDrafts(JobId job) {
        EventSpec spec = EventSpec.of(Actor.reviewJob(job), EventOperation.DRAFT_DISCARDED)
                .refs(EventRefs.job(job));
        return tx.execute(status -> events.within(spec, history -> {
            jdbc.sql("UPDATE finding_submission SET discarded = 1 WHERE job_id = ?")
                    .param(job.value())
                    .update();
            // A draft another job submitted too, and has not discarded, is still that job's: it may resume (F11-2).
            // A draft with a pending edit is the user's now: the edit waits for an export (wave M3 review, F16-1)
            String drafts = """
                    SELECT f.key FROM finding f
                    WHERE f.origin = 'SUBMISSION' AND f.status = 'DRAFT'
                        AND f.key IN (SELECT finding_key FROM finding_submission WHERE job_id = ?)
                        AND f.key NOT IN (
                            SELECT finding_key FROM finding_submission WHERE job_id <> ? AND discarded = 0)
                        AND f.key NOT IN (SELECT finding_key FROM pending_edit WHERE state = 'PENDING')
                    """;
            jdbc.sql("DELETE FROM finding_anchor WHERE finding_key IN (" + drafts + ")")
                    .param(job.value())
                    .param(job.value())
                    .update();
            jdbc.sql("DELETE FROM finding_flow WHERE finding_key IN (" + drafts + ")")
                    .param(job.value())
                    .param(job.value())
                    .update();
            return jdbc.sql("DELETE FROM finding WHERE key IN (" + drafts + ")")
                    .param(job.value())
                    .param(job.value())
                    .update();
        }));
    }

    @Override
    public List<FindingSubmission> submissions(JobId job) {
        return jdbc.sql("SELECT submission_json FROM finding_submission WHERE job_id = ? ORDER BY position")
                .param(job.value())
                .query((rs, row) -> SubmissionJson.decode(rs.getString(1)))
                .list();
    }

    @Override
    public SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission s) {
        // Only a merged row is the finding's: the reviewer's own row of this job's human pass, replaced here (F13-6)
        EventSpec spec = EventSpec.of(Actor.reviewJob(scope.job()), EventOperation.MERGED)
                .reason("the review's disposition replaces the reviewer's row of its human pass")
                .head(scope.head())
                .refs(EventRefs.job(scope.job()));
        return tx.execute(status -> events.within(spec, history -> {
            List<String> errors = new ArrayList<>();

            if (!scope.previousIds().contains(s.id())) {
                errors.add(s.id() + " is not in the previous review");
            }

            if (s.rationale().isBlank()) {
                errors.add("rationale is blank");
            }

            // The review job exported the reviewer's decision before the run: that row is theirs (wave M2b review,
            // E-6).
            // Only a row that closes the finding decides it: a text or severity edit is stored as Open and decides
            // nothing, so the agent's disposition replaces it (F13-6)
            boolean reviewers = jdbc.sql("""
                                            SELECT COUNT(*) FROM disposition
                                            WHERE file_id = ? AND job_id = ? AND by = 'human'
                                                AND disposition IN ('FIXED', 'NOT_RELEVANT', 'VOIDED')
                                            """)
                            .param(s.id().toString())
                            .param(scope.job().value())
                            .query(Integer.class)
                            .single()
                    > 0;
            if (reviewers) {
                errors.add(s.id() + " was decided by the reviewer in this job's human pass, before the review ran:"
                        + " its disposition is theirs, as the review log's human pass entry says. Carry it forward");
            }

            if (!errors.isEmpty()) {
                return new SubmissionResult.Rejected(errors);
            }

            jdbc.sql("DELETE FROM disposition WHERE file_id = ? AND job_id = ?")
                    .param(s.id().toString())
                    .param(scope.job().value())
                    .update();

            jdbc.sql("INSERT INTO disposition (file_id, job_id, disposition, rationale) " + "VALUES (?, ?, ?, ?)")
                    .param(s.id().toString())
                    .param(scope.job().value())
                    .param(s.disposition().name())
                    .param(s.rationale())
                    .update();

            return new SubmissionResult.Accepted(s.id().toString());
        }));
    }

    @Override
    public SubmissionResult submitHint(ReviewScope scope, HintSubmission s) {
        List<String> errors = new ArrayList<>();

        if (s.text().isBlank()) {
            errors.add("text is blank");
        }

        if (s.text().length() > HintSubmission.MAX_TEXT) {
            errors.add("text is longer than " + HintSubmission.MAX_TEXT + " characters");
        }

        // Git outside the transaction, as for findings
        s.anchor().ifPresent(a -> checkAnchor(scope, diffs.diff(scope.base(), scope.head()), a, errors));

        if (!errors.isEmpty()) {
            return new SubmissionResult.Rejected(errors);
        }

        return tx.execute(status -> {
            int stored = jdbc.sql("SELECT COUNT(*) FROM hint WHERE job_id = ?")
                    .param(scope.job().value())
                    .query(Integer.class)
                    .single();
            if (stored >= MAX_HINTS_PER_JOB) {
                return new SubmissionResult.Rejected(
                        List.of("this job already submitted " + MAX_HINTS_PER_JOB + " hints, the most one review may"));
            }

            String hintId = ids.next();
            jdbc.sql("INSERT INTO hint (id, job_id, unit, anchor_json, kind, text, state) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                    .param(hintId)
                    .param(scope.job().value())
                    .param(s.unitId().isPresent() ? s.unitId().get() : null)
                    .param(s.anchor().isPresent() ? s.anchor().get().toString() : null)
                    .param(s.kind().name())
                    .param(s.text())
                    .param("ACTIVE")
                    .update();

            return new SubmissionResult.Accepted("hint-" + hintId);
        });
    }

    private void checkAnchor(ReviewScope scope, PrDiff diff, AnchorInput a, List<String> errors) {
        CommitSha commit = a.side() == Side.HEAD ? scope.head() : diff.mergeBase();
        Optional<byte[]> blob = git.blob(commit, a.path());

        if (blob.isEmpty()) {
            errors.add(a.path() + " does not exist at " + a.side());
            return;
        }

        List<String> lines = List.of(new String(blob.get(), StandardCharsets.UTF_8).split("\n", -1));
        LineRange r = a.lines();

        if (r.end() > lines.size()) {
            errors.add(a.path() + ":" + r + " is past the end of the file");
            return;
        }

        String actual = String.join("\n", lines.subList(r.start() - 1, r.end()));

        if (!actual.equals(a.quotedText())) {
            errors.add(a.path() + ":" + r + " does not match the quoted text (expected exact match)");
        }
    }

    private static boolean touchesDiff(PrDiff diff, AnchorInput a) {
        return diff.file(a.path()).stream()
                .flatMap(f -> f.hunks().stream())
                .flatMap(h -> h.lines().stream())
                .filter(l -> l.kind() != DiffLine.Kind.CONTEXT)
                .anyMatch(l -> {
                    var n = a.side() == Side.HEAD ? l.headLine() : l.baseLine();
                    return n.isPresent() && a.lines().contains(n.getAsInt());
                });
    }

    @Override
    public List<FindingView> findings(PrNumber pr) {
        List<FindingKey> keys = jdbc.sql("SELECT key FROM finding WHERE pr_number = ?")
                .param(pr.value())
                .query((rs, rowNum) -> FindingKey.of(rs.getString("key")))
                .list();

        List<FindingView> results = new ArrayList<>();
        for (FindingKey key : keys) {
            loadFinding(key).ifPresent(results::add);
        }

        results.sort(Comparator.comparing(FindingView::severity)
                .thenComparing(f -> f.fileId().map(FindingFileId::n).orElse(Integer.MAX_VALUE))
                .thenComparing(f -> f.key().value()));
        return results;
    }

    @Override
    public Optional<FindingView> finding(FindingKey key) {
        return loadFinding(key);
    }

    @Override
    public Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
        return jdbc
                .sql("SELECT key FROM finding WHERE pr_number = ? AND status = ? AND file_id IS NOT NULL")
                .params(pr.value(), FindingStatus.OPEN.name())
                .query((rs, rowNum) -> FindingKey.of(rs.getString("key")))
                .list()
                .stream()
                .map(this::loadFinding)
                .flatMap(Optional::stream)
                .filter(f -> f.fileId().isPresent())
                .collect(LinkedHashMap::new, (map, f) -> map.put(f.fileId().get(), f), LinkedHashMap::putAll);
    }

    @Override
    public Map<FindingFileId, Disposition> latestDispositions(PrNumber pr) {
        return jdbc
                .sql("SELECT d.file_id, d.disposition FROM disposition d "
                        + "WHERE d.file_id LIKE ? || '-%' AND d.merged = 1 "
                        + "ORDER BY d.job_id DESC")
                .param(pr.value())
                .query((rs, rowNum) -> {
                    String fileIdStr = rs.getString("file_id");
                    String dispositionStr = rs.getString("disposition");
                    return FindingFileId.parse(fileIdStr).map(id -> Map.entry(id, Disposition.valueOf(dispositionStr)));
                })
                .list()
                .stream()
                .flatMap(Optional::stream)
                .collect(
                        LinkedHashMap::new,
                        (map, e) -> map.putIfAbsent(e.getKey(), e.getValue()),
                        LinkedHashMap::putAll);
    }

    private record FindingData(
            PrNumber pr,
            Optional<FindingFileId> fileId,
            dev.joao.skeptic.core.model.Severity severity,
            String title,
            Optional<dev.joao.skeptic.core.model.Introduced> introduced,
            FindingOrigin origin,
            FindingStatus status) {}

    private Optional<FindingView> loadFinding(FindingKey key) {
        Optional<FindingData> data = jdbc.sql(
                        "SELECT pr_number, file_id, current_severity, title, introduced, origin, status FROM finding WHERE key = ?")
                .param(key.value())
                .query((rs, rowNum) -> {
                    PrNumber pr = PrNumber.of(rs.getInt("pr_number"));
                    String fileIdStr = rs.getString("file_id");
                    Optional<FindingFileId> fileId =
                            fileIdStr != null ? FindingFileId.parse(fileIdStr) : Optional.empty();
                    dev.joao.skeptic.core.model.Severity severity =
                            dev.joao.skeptic.core.model.Severity.valueOf(rs.getString("current_severity"));
                    String title = rs.getString("title");
                    Optional<dev.joao.skeptic.core.model.Introduced> introduced = Optional.ofNullable(
                                    rs.getString("introduced"))
                            .map(dev.joao.skeptic.core.model.Introduced::valueOf);
                    FindingOrigin origin = origin(rs.getString("origin"));
                    FindingStatus status = FindingStatus.valueOf(rs.getString("status"));

                    return new FindingData(pr, fileId, severity, title, introduced, origin, status);
                })
                .optional();

        return data.map(d -> {
            List<Anchor> anchors = loadAnchors(key);
            List<FlowStep> flow = loadFlow(key);
            return new FindingView(
                    key, d.pr, d.fileId, d.severity, d.title, d.introduced, d.origin, d.status, anchors, flow);
        });
    }

    /**
     * The stored origin. Rows the merger wrote carry its merge origin: {@code BOTH} and {@code FILE_ONLY} are in the
     * file, {@code NOT_IN_FILE} was only submitted.
     */
    public static FindingOrigin origin(String stored) {
        return switch (stored) {
            case "BOTH", "FILE_ONLY" -> FindingOrigin.FILE;
            case "NOT_IN_FILE" -> FindingOrigin.SUBMISSION;
            default -> FindingOrigin.valueOf(stored);
        };
    }

    private List<Anchor> loadAnchors(FindingKey key) {
        return jdbc.sql("SELECT commit_sha, path, side, line_start, line_end, quoted_sha256, role, derived "
                        + "FROM finding_anchor WHERE finding_key = ? ORDER BY position")
                .params(key.value())
                .query((rs, rowNum) -> new Anchor(
                        CommitSha.of(rs.getString("commit_sha")),
                        dev.joao.skeptic.core.model.RepoPath.of(rs.getString("path")),
                        Side.valueOf(rs.getString("side")),
                        LineRange.of(rs.getInt("line_start"), rs.getInt("line_end")),
                        rs.getString("quoted_sha256"),
                        AnchorRole.valueOf(rs.getString("role")),
                        rs.getBoolean("derived")))
                .list();
    }

    private List<FlowStep> loadFlow(FindingKey key) {
        return jdbc.sql(
                        "SELECT symbol_id, path, line, note, computed FROM finding_flow WHERE finding_key = ? ORDER BY position")
                .params(key.value())
                .query((rs, rowNum) -> {
                    String symbolId = rs.getString("symbol_id");
                    String path = rs.getString("path");
                    Integer line = (Integer) rs.getObject("line");

                    return new FlowStep(
                            symbolId != null
                                    ? Optional.of(dev.joao.skeptic.core.model.SymbolId.of(symbolId))
                                    : Optional.empty(),
                            path != null
                                    ? Optional.of(dev.joao.skeptic.core.model.RepoPath.of(path))
                                    : Optional.empty(),
                            line != null ? java.util.OptionalInt.of(line) : java.util.OptionalInt.empty(),
                            rs.getString("note"),
                            rs.getBoolean("computed"));
                })
                .list();
    }
}
