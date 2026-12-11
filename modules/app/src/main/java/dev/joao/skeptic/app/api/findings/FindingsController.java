package dev.joao.skeptic.app.api.findings;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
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
    private final FindingExtras extras;

    public FindingsController(
            PrHeads heads,
            FindingQuery findings,
            WorkspaceReviewFiles reviewFiles,
            ReviewFileLint lint,
            PendingEdits edits,
            FindingExtras extras) {
        this.heads = heads;
        this.findings = findings;
        this.reviewFiles = reviewFiles;
        this.lint = lint;
        this.edits = edits;
        this.extras = extras;
    }

    /** The contract's review file: the raw Markdown, a little metadata, and whether edits can be exported. */
    public record ReviewFileJson(String path, String raw, MetadataJson metadata, boolean readOnly, LintJson lint) {}

    /** What the review file's metadata table says. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record MetadataJson(OptionalInt pr, Optional<String> reviewedAt, Optional<String> verdict) {}

    /** The lint verdict. {@code errors} quote the file and are untrusted. */
    public record LintJson(ReviewFileLint.Status status, List<String> errors) {}

    /**
     * Findings by severity, then file id, with their anchors, status, pending edits, the agent's proposals waiting and
     * their thread's size.
     */
    @GetMapping("/api/prs/{n}/findings")
    public List<FindingJson> findings(@PathVariable("n") String n) {
        PrNumber pr = heads.pr(n);
        Map<String, String> bodies = reviewFiles.bodies(pr);
        List<FindingView> views = findings.findings(pr);
        Map<FindingKey, FindingJson.Extras> extra =
                extras.of(pr, views.stream().map(FindingView::key).toList());
        return views.stream()
                .map(view -> FindingJson.of(view, bodies, extra.getOrDefault(view.key(), FindingJson.Extras.NONE)))
                .toList();
    }

    /** The most closed edits a finding carries in {@code /findings}, the newest (F17-3). */
    static final int FINDING_CLOSED_EDITS = FindingExtras.FINDING_CLOSED_EDITS;

    /** The most closed edits {@code /closed-edits} answers at once. */
    static final int CLOSED_EDITS_MAX = 500;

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
                .map(c -> FindingJson.ClosedEditJson.of(c, extras.reopenAs()))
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
