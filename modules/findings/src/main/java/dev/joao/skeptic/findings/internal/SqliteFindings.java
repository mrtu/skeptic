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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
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

    public SqliteFindings(
            JdbcClient jdbc, TransactionTemplate tx, GitObjects git, DiffSource diffs, UlidGenerator ids) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.git = git;
        this.diffs = diffs;
        this.ids = ids;
    }

    @Override
    public SubmissionResult submitFinding(ReviewScope scope, FindingSubmission s) {
        return tx.execute(status -> {
            List<String> errors = new ArrayList<>();

            if (!s.id().pr().equals(scope.pr())) {
                errors.add("finding id " + s.id() + " is not for PR " + scope.pr());
            }

            if (s.title().isBlank()) {
                errors.add("title is blank");
            }

            long primaries = s.anchors().stream()
                    .filter(a -> a.role() == AnchorRole.PRIMARY)
                    .count();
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

            // One finding per file id per PR (DESIGN D8): a resubmission, or a finding of an earlier review that this
            // job submits again, keeps its key, origin and status
            Optional<FindingKey> existing = jdbc.sql("SELECT key FROM finding WHERE pr_number = ? AND file_id = ?")
                    .params(scope.pr().value(), s.id().toString())
                    .query((rs, rowNum) -> FindingKey.of(rs.getString("key")))
                    .optional();

            FindingKey key = existing.orElseGet(() -> FindingKey.of(ids.next()));

            if (existing.isPresent()) {
                jdbc.sql("DELETE FROM finding_anchor WHERE finding_key = ?")
                        .params(key.value())
                        .update();
                jdbc.sql("DELETE FROM finding_flow WHERE finding_key = ?")
                        .params(key.value())
                        .update();
                jdbc.sql("UPDATE finding SET current_severity = ?, title = ?, introduced = ? WHERE key = ?")
                        .params(s.severity().name(), s.title(), s.introduced().name(), key.value())
                        .update();
            } else {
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
            }

            int pos = 0;
            for (AnchorInput a : s.anchors()) {
                CommitSha commit = a.side() == Side.HEAD ? scope.head() : diff.mergeBase();
                String actualText = git.blob(commit, a.path())
                        .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                        .map(content -> {
                            List<String> lines = List.of(content.split("\n", -1));
                            return String.join(
                                    "\n",
                                    lines.subList(
                                            a.lines().start() - 1, a.lines().end()));
                        })
                        .orElse("");

                jdbc.sql(
                                "INSERT INTO finding_anchor (finding_key, position, commit_sha, path, side, line_start, line_end, quoted_sha256, role, derived) "
                                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                        .params(
                                key.value(),
                                pos++,
                                commit.hex(),
                                a.path().value(),
                                a.side().name(),
                                a.lines().start(),
                                a.lines().end(),
                                sha256(actualText),
                                a.role().name(),
                                false)
                        .update();
            }

            pos = 0;
            for (FlowStep step : s.flow()) {
                jdbc.sql("INSERT INTO finding_flow (finding_key, position, symbol_id, path, line, note, computed) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                        .param(key.value())
                        .param(pos++)
                        .param(step.symbol().isPresent() ? step.symbol().get().value() : null)
                        .param(step.path().isPresent() ? step.path().get().value() : null)
                        .param(step.line().isPresent() ? step.line().getAsInt() : null)
                        .param(step.note())
                        .param(step.computed())
                        .update();
            }

            jdbc.sql("""
                            INSERT INTO finding_submission (job_id, file_id, position, finding_key, submission_json)
                            VALUES (?, ?, (SELECT COALESCE(MAX(position), 0) + 1 FROM finding_submission WHERE job_id = ?),
                                ?, ?)
                            ON CONFLICT (job_id, file_id) DO UPDATE SET
                                finding_key = excluded.finding_key,
                                submission_json = excluded.submission_json
                            """)
                    .param(scope.job().value())
                    .param(s.id().toString())
                    .param(scope.job().value())
                    .param(key.value())
                    .param(SubmissionJson.encode(s))
                    .update();

            return new SubmissionResult.Accepted(key.value());
        });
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
        return tx.execute(status -> {
            List<String> errors = new ArrayList<>();

            if (!scope.previousIds().contains(s.id())) {
                errors.add(s.id() + " is not in the previous review");
            }

            if (s.rationale().isBlank()) {
                errors.add("rationale is blank");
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
        });
    }

    @Override
    public SubmissionResult submitHint(ReviewScope scope, HintSubmission s) {
        return tx.execute(status -> {
            List<String> errors = new ArrayList<>();

            if (s.text().isBlank()) {
                errors.add("text is blank");
            }

            if (s.text().length() > HintSubmission.MAX_TEXT) {
                errors.add("text is longer than " + HintSubmission.MAX_TEXT + " characters");
            }

            s.anchor().ifPresent(a -> checkAnchor(scope, diffs.diff(scope.base(), scope.head()), a, errors));

            if (!errors.isEmpty()) {
                return new SubmissionResult.Rejected(errors);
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

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
                        + "WHERE d.file_id LIKE ? || '-%' "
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
    static FindingOrigin origin(String stored) {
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
