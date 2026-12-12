package dev.joao.skeptic.app.api.prs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.app.api.prs.ReviewStatuses.ReviewStatusJson;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.FindingCounts;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Snapshotted PRs ({@code /api/prs}, {@code /api/prs/{n}}) with where each one's review stands, and a PR's review
 * history ({@code /api/prs/{n}/reviews}). PR text (title, body, author) and review file text are untrusted and only
 * ever leave as JSON strings. The list reads the jobs table once for every PR, never once per PR, and sends each PR's
 * open findings per severity, so the queue needs no findings request per PR (FIX-23, UX-7).
 */
@RestController
@RequestMapping(path = "/api/prs", produces = MediaType.APPLICATION_JSON_VALUE)
public class PrsController {

    private static final Set<String> FILTERS = Set.of("review-requested", "all");
    private static final Set<String> STATES = Set.of("OPEN", "CLOSED", "MERGED");

    /** How many of a PR's latest jobs are searched for its last promoted review. */
    static final int REVIEW_SEARCH = 100;

    private final PrSnapshots snapshots;
    private final JobQueue queue;
    private final ObjectProvider<ReviewRuns> reviewRuns;
    private final PrHeads heads;
    private final ReviewStatuses statuses;
    private final ObjectProvider<FindingCounts> findings;

    /** Findings still to act on, the ones {@code findingCounts} counts: open, or fixed once and back. */
    static final Set<FindingStatus> OPEN = EnumSet.of(FindingStatus.OPEN, FindingStatus.REGRESSED);

    @Autowired
    public PrsController(
            PrSnapshots snapshots,
            JobQueue queue,
            ObjectProvider<ReviewRuns> reviewRuns,
            PrHeads heads,
            ReviewStatuses statuses,
            ObjectProvider<FindingCounts> findings) {
        this.snapshots = snapshots;
        this.queue = queue;
        this.reviewRuns = reviewRuns;
        this.heads = heads;
        this.statuses = statuses;
        this.findings = findings;
    }

    /** A controller with no findings store: every PR's {@code findingCounts} is empty. */
    public PrsController(
            PrSnapshots snapshots,
            JobQueue queue,
            ObjectProvider<ReviewRuns> reviewRuns,
            PrHeads heads,
            ReviewStatuses statuses) {
        this(snapshots, queue, reviewRuns, heads, statuses, noFindings());
    }

    private static ObjectProvider<FindingCounts> noFindings() {
        return new StaticListableBeanFactory().getBeanProvider(FindingCounts.class);
    }

    /** A controller that finds no review files and no rebase verdicts. */
    public PrsController(PrSnapshots snapshots, JobQueue queue, ObjectProvider<ReviewRuns> reviewRuns, PrHeads heads) {
        this(snapshots, queue, reviewRuns, heads, ReviewStatuses.withoutFiles());
    }

    /**
     * The contract's {@code PrSummary}.
     *
     * @param reviewedHead the head of the PR's review file, the same as {@code review.reviewedHead}
     * @param findingCounts open and regressed findings per severity, severities with none left out
     * @param review where the review stands (UX §3.2)
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record PrSummary(
            int number,
            String title,
            String author,
            String url,
            String state,
            String head,
            Optional<String> reviewedHead,
            String reviewState,
            Map<String, Integer> findingCounts,
            Instant updatedAt,
            ReviewStatusJson review) {}

    /** The contract's {@code PrHead}. */
    public record PrHead(String head, String mergeBase, Instant syncedAt) {}

    /** The contract's {@code PrDetail}: a {@code PrSummary} and the snapshot of the latest synced head. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record PrDetail(
            int number,
            String title,
            String author,
            String url,
            String state,
            String head,
            Optional<String> reviewedHead,
            String reviewState,
            Map<String, Integer> findingCounts,
            Instant updatedAt,
            ReviewStatusJson review,
            String baseRef,
            String mergeBase,
            String baseTip,
            List<PrHead> heads,
            List<Integer> stackParents,
            List<String> linearIds,
            Optional<String> reviewFilePath,
            String body) {}

    /**
     * Every snapshotted PR, newest activity first. Until the poller (a later WP) records review requests, both
     * filters return every snapshotted PR.
     */
    @GetMapping
    public List<PrSummary> list(@RequestParam(defaultValue = "review-requested") String filter) {
        if (!FILTERS.contains(filter)) {
            throw ApiProblems.badRequest("filter must be one of review-requested, all");
        }
        List<Job> all = queue.list(JobFilter.all()).stream()
                .filter(j -> j.prNumber().isPresent())
                .toList();
        Map<Integer, List<Job>> jobs =
                all.stream().collect(Collectors.groupingBy(j -> j.prNumber().getAsInt()));
        ReviewStatuses.Request request = statuses.forRequest(all);
        Map<PrNumber, Map<Severity, Integer>> counts = openCounts();
        return snapshots.list().stream()
                .flatMap(pr -> snapshots.latest(pr).stream())
                .map(latest -> summary(latest, jobs.getOrDefault(latest.pr().value(), List.of()), request, counts))
                .sorted(Comparator.comparing(PrSummary::updatedAt)
                        .reversed()
                        .thenComparing(PrSummary::number, Comparator.reverseOrder()))
                .toList();
    }

    @GetMapping("/{n}")
    public PrDetail get(@PathVariable("n") String n) {
        PrNumber pr = PrHeads.number(n).orElseThrow(() -> ApiProblems.notFound("No PR " + n));
        PrSnapshot latest = snapshots.latest(pr).orElseThrow(() -> ApiProblems.notFound("PR " + n + " is not synced"));
        List<Job> jobs = queue.list(JobFilter.forPr(pr.value()));
        PrSummary summary = summary(latest, jobs, statuses.forRequest(jobs), openCounts());
        return new PrDetail(
                summary.number(),
                summary.title(),
                summary.author(),
                summary.url(),
                summary.state(),
                summary.head(),
                summary.reviewedHead(),
                summary.reviewState(),
                summary.findingCounts(),
                summary.updatedAt(),
                summary.review(),
                latest.baseRef(),
                latest.mergeBase().hex(),
                latest.baseTip().hex(),
                snapshots.history(pr).stream()
                        .map(s -> new PrHead(s.head().hex(), s.mergeBase().hex(), s.syncedAt()))
                        .toList(),
                latest.context().stackParents().stream().map(PrNumber::value).toList(),
                latest.context().linearIds(),
                reviewFilePath(pr),
                latest.context().body());
    }

    /**
     * The PR's review history, newest first: Skeptic's review, export and carry-forward jobs merged with the review
     * file's Review log (UX §1.1, P1). A PR never synced is a 404, a review file that can't be read a 409.
     */
    @GetMapping("/{n}/reviews")
    public List<ReviewRunJson> reviews(@PathVariable("n") String n) {
        PrNumber pr = heads.pr(n);
        return statuses.history(pr, queue.list(JobFilter.forPr(pr.value())));
    }

    /**
     * The contract's {@code ReviewThread}. Comment text is untrusted and leaves only as JSON strings. GitHub's side,
     * commits and original line are left out when sync did not keep them (FIX-37).
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ThreadJson(
            String id,
            String path,
            int line,
            Optional<Side> side,
            boolean resolved,
            List<CommentJson> comments,
            Optional<String> commit,
            Optional<String> originalCommit,
            Optional<Integer> originalLine,
            boolean outdated) {}

    /** One comment of a {@link ThreadJson}. */
    public record CommentJson(String author, String body, Instant createdAt) {}

    /**
     * The review threads of the sync snapshot at {@code head} (the latest by default). A thread on the whole PR, or
     * one GitHub no longer places on a line, has no place in the diff and is left out.
     */
    @GetMapping("/{n}/threads")
    public List<ThreadJson> threads(@PathVariable("n") String n, @RequestParam("head") Optional<String> head) {
        PrSnapshot snapshot = heads.snapshot(n, head);
        return snapshot.context().threads().stream()
                .filter(t -> t.path().isPresent()
                        && t.line().filter(line -> line >= 1).isPresent())
                .map(t -> new ThreadJson(
                        t.id(),
                        t.path().orElseThrow().value(),
                        t.line().orElseThrow(),
                        t.side(),
                        t.resolved(),
                        t.comments().stream()
                                .map(c -> new CommentJson(c.author(), c.body(), c.createdAt()))
                                .toList(),
                        t.commit().map(CommitSha::hex),
                        t.originalCommit().map(CommitSha::hex),
                        t.originalLine(),
                        t.outdated()))
                .toList();
    }

    /** Where the PR's newest succeeded review promoted its file (DESIGN §5.4, the path {@code skeptic review} prints). */
    Optional<String> reviewFilePath(PrNumber pr) {
        ReviewRuns runs = reviewRuns.getIfAvailable();
        if (runs == null) {
            return Optional.empty();
        }
        return queue
                .latest(new JobFilter(OptionalInt.of(pr.value()), Optional.of(JobStatus.SUCCEEDED)), REVIEW_SEARCH)
                .stream()
                .filter(job -> job.type() == JobType.REVIEW)
                .flatMap(job -> runs.find(job.id()).flatMap(ReviewRuns.ReviewRun::promotedPath).stream())
                .map(path -> path.toAbsolutePath().toString())
                .findFirst();
    }

    /** The PR's summary from its latest snapshot and every job it has. */
    private PrSummary summary(
            PrSnapshot latest,
            List<Job> jobs,
            ReviewStatuses.Request request,
            Map<PrNumber, Map<Severity, Integer>> counts) {
        Optional<Job> lastJob =
                jobs.stream().max(Comparator.comparing(Job::created).thenComparing(j -> j.id().value()));
        ReviewStatusJson review = request.status(latest, jobs);
        Instant updatedAt = lastJob.map(PrsController::lastActivity)
                .filter(t -> t.isAfter(latest.syncedAt()))
                .orElse(latest.syncedAt());
        return new PrSummary(
                latest.pr().value(),
                latest.title(),
                latest.author(),
                latest.url(),
                state(latest.context().state()),
                latest.head().hex(),
                review.reviewedHead(),
                reviewState(lastJob),
                findingCounts(counts, latest.pr()),
                updatedAt,
                review);
    }

    /**
     * Every PR's open and regressed findings per severity, in one grouped query for the request (wave UXb review,
     * U7-6), none when there is no store.
     */
    Map<PrNumber, Map<Severity, Integer>> openCounts() {
        FindingCounts counts = findings.getIfAvailable();
        return counts == null ? Map.of() : counts.byPrAndSeverity(OPEN);
    }

    /** The PR's open and regressed findings per severity, by the severity's name. */
    static Map<String, Integer> findingCounts(Map<PrNumber, Map<Severity, Integer>> counts, PrNumber pr) {
        Map<String, Integer> named = new TreeMap<>();
        counts.getOrDefault(pr, Map.of()).forEach((severity, n) -> named.put(severity.name(), n));
        return named;
    }

    private static Instant lastActivity(Job job) {
        return job.finished().or(job::started).orElse(job.created());
    }

    /**
     * The latest job's status. Promoted reviews (FIN-3, WF-2) will add {@code reviewed} and {@code behind}; until
     * then a PR with no running or stuck job is {@code none}.
     */
    static String reviewState(Optional<Job> lastJob) {
        return lastJob.map(Job::status)
                .map(status -> switch (status) {
                    case QUEUED, RUNNING -> "running";
                    case NEEDS_ATTENTION -> "needs-attention";
                    default -> "none";
                })
                .orElse("none");
    }

    /** {@code gh} reports OPEN, CLOSED or MERGED. Anything else (an empty state) is a PR synced as open. */
    static String state(String state) {
        String upper = state.toUpperCase(Locale.ROOT);
        return STATES.contains(upper) ? upper : "OPEN";
    }
}
