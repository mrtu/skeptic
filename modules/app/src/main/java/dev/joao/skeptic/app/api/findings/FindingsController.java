package dev.joao.skeptic.app.api.findings;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The findings of a PR, its hints and its review file ({@code /api/prs/{n}/findings}, {@code /hints},
 * {@code /review-file}). Everything from the review file or the agent is untrusted
 * and leaves only as JSON strings, for the UI's sanitiser.
 */
@RestController
@RequestMapping(produces = MediaType.APPLICATION_JSON_VALUE)
public class FindingsController {

    private final PrHeads heads;
    private final FindingQuery findings;
    private final WorkspaceReviewFiles reviewFiles;
    private final ReviewFileLint lint;
    private final PendingEdits edits;

    public FindingsController(
            PrHeads heads,
            FindingQuery findings,
            WorkspaceReviewFiles reviewFiles,
            ReviewFileLint lint,
            PendingEdits edits) {
        this.heads = heads;
        this.findings = findings;
        this.reviewFiles = reviewFiles;
        this.lint = lint;
        this.edits = edits;
    }

    /** The contract's review file: the raw Markdown, a little metadata, and whether edits can be exported. */
    public record ReviewFileJson(String path, String raw, MetadataJson metadata, boolean readOnly, LintJson lint) {}

    /** What the review file's metadata table says. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record MetadataJson(OptionalInt pr, Optional<String> reviewedAt, Optional<String> verdict) {}

    /** The lint verdict. {@code errors} quote the file and are untrusted. */
    public record LintJson(ReviewFileLint.Status status, List<String> errors) {}

    /** Findings by severity, then file id, with their anchors, status and pending edits. */
    @GetMapping("/api/prs/{n}/findings")
    public List<FindingJson> findings(@PathVariable("n") String n) {
        PrNumber pr = heads.pr(n);
        Map<String, String> bodies = reviewFiles.bodies(pr);
        Map<FindingKey, List<FindingJson.PendingEditJson>> pending = edits.pending(pr).stream()
                .collect(Collectors.groupingBy(
                        PendingEdit::finding,
                        Collectors.mapping(FindingJson.PendingEditJson::of, Collectors.toList())));
        // Newest first, so each finding keeps its newest few (F17-3)
        Map<FindingKey, List<FindingJson.ClosedEditJson>> closed = edits.closed(pr).stream()
                .collect(Collectors.groupingBy(
                        c -> c.edit().finding(),
                        Collectors.collectingAndThen(
                                Collectors.mapping(FindingJson.ClosedEditJson::of, Collectors.toList()),
                                list -> list.subList(0, Math.min(list.size(), FINDING_CLOSED_EDITS)))));
        return findings.findings(pr).stream()
                .map(view -> FindingJson.of(
                        view,
                        bodies,
                        pending.getOrDefault(view.key(), List.of()),
                        closed.getOrDefault(view.key(), List.of())))
                .toList();
    }

    /** The most closed edits {@code /closed-edits} answers at once. */
    static final int CLOSED_EDITS_MAX = 500;

    /**
     * The most closed edits a finding carries in {@code /findings}, the newest (F17-3). The rest are in
     * {@code /closed-edits}.
     */
    static final int FINDING_CLOSED_EDITS = 10;

    /**
     * The PR's edits that are no longer pending, the most recently closed first (wave M2c review, F13-2): the edits
     * bar names the ones that lapsed, as a review's own export may have closed them with no export job to show. With
     * {@code lapsed=true} only those, so the edits an export wrote after a lapse never push it out of the bar's
     * window (F17-3).
     */
    @GetMapping("/api/prs/{n}/closed-edits")
    public List<FindingJson.ClosedEditJson> closedEdits(
            @PathVariable("n") String n,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "lapsed", defaultValue = "false") boolean lapsed) {
        PrNumber pr = heads.pr(n);
        if (limit < 1 || limit > CLOSED_EDITS_MAX) {
            throw ApiProblems.badRequest("limit must be between 1 and " + CLOSED_EDITS_MAX);
        }
        return edits.closed(pr).stream()
                .filter(c -> !lapsed || c.lapsed())
                .limit(limit)
                .map(FindingJson.ClosedEditJson::of)
                .toList();
    }

    /**
     * The agent's hints. The findings module keeps hints per job with no query port yet, so none are served (APP-3
     * asks for {@code FindingQuery.hints(pr)}): an empty list keeps the workspace working meanwhile.
     */
    @GetMapping("/api/prs/{n}/hints")
    public List<Object> hints(@PathVariable("n") String n, @RequestParam("head") Optional<String> head) {
        heads.snapshot(n, head);
        return List.of();
    }

    /**
     * The PR's review file with its lint verdict. A file that fails the linter is read-only (DESIGN §7.8): export
     * is refused and the UI shows the errors.
     */
    @GetMapping("/api/prs/{n}/review-file")
    public ReviewFileJson reviewFile(@PathVariable("n") String n) {
        PrNumber pr = heads.pr(n);
        WorkspaceReviewFiles.Read read =
                reviewFiles.find(pr).orElseThrow(() -> ApiProblems.notFound("PR " + n + " has no review file"));
        byte[] bytes = read.bytes();
        ReviewFileLint.Result result = lint.lint(pr, read.path(), bytes);
        Optional<ReviewFileView> view = WorkspaceReviewFiles.view(read);
        Optional<Metadata> metadata = view.flatMap(ReviewFileView::metadata);
        return new ReviewFileJson(
                read.path().toString(),
                new String(bytes, StandardCharsets.UTF_8),
                new MetadataJson(
                        metadata.map(m -> OptionalInt.of(m.pr().value())).orElse(OptionalInt.empty()),
                        metadata.flatMap(Metadata::reviewPerformed).map(LocalDate::toString),
                        metadata.flatMap(Metadata::verdict).or(() -> view.flatMap(ReviewFileView::verdict))),
                result.status() == ReviewFileLint.Status.FAILED,
                new LintJson(result.status(), result.errors()));
    }
}
