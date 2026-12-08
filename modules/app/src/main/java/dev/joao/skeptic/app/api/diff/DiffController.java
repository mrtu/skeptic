package dev.joao.skeptic.app.api.diff;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrSnapshot;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The changed files of a synced head, one file's diff, and the viewed marks ({@code /api/prs/{n}/files},
 * {@code /diff}, {@code /viewed}). Diffs come from {@code DiffSource}, merge-base to head, with hunk starts as git
 * prints them ({@code @@ -0,0 +1,3 @@} for an added file). File names and lines are untrusted and leave only as JSON
 * strings.
 */
@RestController
@RequestMapping(path = "/api/prs/{n}", produces = MediaType.APPLICATION_JSON_VALUE)
public class DiffController {

    /** Files above this size are fingerprinted by size, not read, when marked viewed. */
    static final long FINGERPRINT_READ_LIMIT = 32L * 1024 * 1024;

    /** More changed lines than this and the diff is not sent ({@code tooLarge}). */
    static final int MAX_CHANGED_LINES = 3000;

    /** More line text than this and the diff is not sent ({@code tooLarge}). */
    static final long MAX_DIFF_TEXT_BYTES = 1024L * 1024;

    private final PrHeads heads;
    private final PrDiffs diffs;
    private final GitObjects git;
    private final FindingQuery findings;
    private final ViewedStore viewed;

    public DiffController(PrHeads heads, PrDiffs diffs, GitObjects git, FindingQuery findings, ViewedStore viewed) {
        this.heads = heads;
        this.diffs = diffs;
        this.git = git;
        this.findings = findings;
        this.viewed = viewed;
    }

    /** The contract's {@code ChangedFile}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ChangedFileJson(
            String path,
            Optional<String> basePath,
            ChangeType change,
            OptionalInt similarity,
            int additions,
            int deletions,
            boolean binary,
            boolean viewed,
            OptionalInt findingCount) {}

    /** The contract's {@code FileDiff}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record FileDiffJson(
            String path,
            Optional<String> basePath,
            ChangeType change,
            boolean binary,
            String mergeBase,
            String head,
            List<HunkJson> hunks,
            Optional<Boolean> tooLarge) {}

    /** The contract's {@code Hunk}: starts and counts exactly as in git's {@code @@} line. */
    public record HunkJson(int baseStart, int baseCount, int headStart, int headCount, List<LineJson> lines) {}

    /** The contract's {@code DiffLine}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record LineJson(
            DiffLine.Kind kind,
            OptionalInt baseLine,
            OptionalInt headLine,
            String text,
            Optional<Boolean> noNewlineAtEnd) {}

    /** The body and answer of {@code /viewed}. */
    public record ViewedJson(boolean viewed) {}

    @GetMapping("/files")
    public List<ChangedFileJson> files(@PathVariable("n") String n, @RequestParam("head") Optional<String> head) {
        PrSnapshot snapshot = heads.snapshot(n, head);
        PrDiff diff = diffs.of(snapshot);
        Map<String, Integer> counts = findingCounts(snapshot.pr());
        Map<String, String> marks = viewed.fingerprints(snapshot.pr());
        return diff.files().stream()
                .map(file -> {
                    String path = file.path().value();
                    String mark = marks.get(path);
                    boolean isViewed = mark != null && mark.equals(fingerprint(diff, file));
                    Integer count = counts.get(path);
                    return new ChangedFileJson(
                            path,
                            basePath(file),
                            file.change(),
                            renamedOrCopied(file) ? OptionalInt.of(file.similarity()) : OptionalInt.empty(),
                            file.additions(),
                            file.deletions(),
                            file.binary(),
                            isViewed,
                            count == null ? OptionalInt.empty() : OptionalInt.of(count));
                })
                .toList();
    }

    @GetMapping("/diff")
    public FileDiffJson diff(
            @PathVariable("n") String n,
            @RequestParam("head") Optional<String> head,
            @RequestParam("path") String path) {
        PrSnapshot snapshot = heads.snapshot(n, head);
        PrDiff diff = diffs.of(snapshot);
        FileDiff file = file(diff, path);
        boolean tooLarge = tooLarge(file);
        return new FileDiffJson(
                file.path().value(),
                basePath(file),
                file.change(),
                file.binary(),
                diff.mergeBase().hex(),
                diff.head().hex(),
                tooLarge
                        ? List.of()
                        : file.hunks().stream().map(DiffController::hunk).toList(),
                tooLarge ? Optional.of(true) : Optional.empty());
    }

    /**
     * Over {@link #MAX_CHANGED_LINES} changed lines or {@link #MAX_DIFF_TEXT_BYTES} of line text, a file's diff is
     * sent without hunks, as GitHub does for a generated or lock file, so the page never renders it whole (U3-1).
     */
    static boolean tooLarge(FileDiff file) {
        if (file.additions() + file.deletions() > MAX_CHANGED_LINES) {
            return true;
        }
        long bytes = 0;
        for (Hunk hunk : file.hunks()) {
            for (DiffLine line : hunk.lines()) {
                // UTF-16 length is a lower bound for UTF-8 bytes, and close enough for source code
                bytes += line.text().length() + 1;
                if (bytes > MAX_DIFF_TEXT_BYTES) {
                    return true;
                }
            }
        }
        return false;
    }

    @GetMapping("/viewed")
    public ViewedJson getViewed(
            @PathVariable("n") String n,
            @RequestParam("head") Optional<String> head,
            @RequestParam("path") String path) {
        PrSnapshot snapshot = heads.snapshot(n, head);
        PrDiff diff = diffs.of(snapshot);
        FileDiff file = file(diff, path);
        return new ViewedJson(viewed.fingerprint(snapshot.pr(), file.path())
                .filter(mark -> mark.equals(fingerprint(diff, file)))
                .isPresent());
    }

    /**
     * Marks a file viewed at a head, or clears the mark. The mark keeps the file's content fingerprint at that head,
     * so it lapses when a later head changes the file.
     */
    @PutMapping(path = "/viewed", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> setViewed(
            @PathVariable("n") String n,
            @RequestParam("head") Optional<String> head,
            @RequestParam("path") String path,
            @RequestBody ViewedJson body) {
        PrSnapshot snapshot = heads.snapshot(n, head);
        PrDiff diff = diffs.of(snapshot);
        FileDiff file = file(diff, path);
        PrNumber pr = snapshot.pr();
        if (body.viewed()) {
            viewed.mark(pr, file.path(), fingerprint(diff, file));
        } else {
            viewed.unmark(pr, file.path());
        }
        return ResponseEntity.ok().build();
    }

    /** A file of the diff by its head path, or by its base path for a rename. Anything else is a 404. */
    static FileDiff file(PrDiff diff, String path) {
        return diff.file(PrHeads.repoPath(path))
                .orElseThrow(() -> ApiProblems.notFound("The PR does not change " + path));
    }

    /**
     * What the file is at the diff's head: a hash of its content there, or of its content at the merge-base for a
     * deletion. Equal fingerprints mean the reviewer would see the same file.
     */
    String fingerprint(PrDiff diff, FileDiff file) {
        if (file.headPath().isPresent()) {
            return "head:" + contentHash(diff.head(), file.headPath().get());
        }
        return "deleted:" + contentHash(diff.mergeBase(), file.basePath().orElseThrow());
    }

    private String contentHash(CommitSha commit, RepoPath path) {
        OptionalLong size = git.blobSize(commit, path);
        if (size.isEmpty()) {
            return "missing";
        }
        if (size.getAsLong() > FINGERPRINT_READ_LIMIT) {
            return "size-" + size.getAsLong();
        }
        return git.blob(commit, path).map(DiffController::sha256).orElse("missing");
    }

    /** Findings not voided, per path any of their anchors is on. */
    private Map<String, Integer> findingCounts(PrNumber pr) {
        Map<String, Integer> counts = new HashMap<>();
        findings.findings(pr).stream()
                .filter(f -> f.status() != FindingStatus.VOIDED)
                .forEach(f -> f.anchors().stream()
                        .map(Anchor::path)
                        .map(RepoPath::value)
                        .distinct()
                        .forEach(path -> counts.merge(path, 1, Integer::sum)));
        return counts;
    }

    private static boolean renamedOrCopied(FileDiff file) {
        return file.change() == ChangeType.RENAMED || file.change() == ChangeType.COPIED;
    }

    private static Optional<String> basePath(FileDiff file) {
        return renamedOrCopied(file) ? file.basePath().map(RepoPath::value) : Optional.empty();
    }

    private static HunkJson hunk(Hunk hunk) {
        return new HunkJson(
                hunk.baseStart(),
                hunk.baseCount(),
                hunk.headStart(),
                hunk.headCount(),
                hunk.lines().stream()
                        .map(line -> new LineJson(
                                line.kind(),
                                line.baseLine(),
                                line.headLine(),
                                line.text(),
                                line.noNewlineAtEnd() ? Optional.of(true) : Optional.empty()))
                        .toList());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
