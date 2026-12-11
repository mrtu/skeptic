package dev.joao.skeptic.app.api.jobs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.NewJobs.NewJob;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobRefusedException;
import dev.joao.skeptic.jobs.StageResult;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.text.Credentials;
import dev.joao.skeptic.workflows.text.UntrustedText;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The job queue over REST ({@code /api/jobs}, DESIGN §5, §13). Progress streams from {@link JobEventsController}. */
@RestController
@RequestMapping(path = "/api/jobs", produces = MediaType.APPLICATION_JSON_VALUE)
public class JobsController {

    /** How many of the latest events a job detail carries. The SSE stream has them all. */
    static final int RECENT_EVENTS = 50;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JobQueue queue;
    private final JobEventStream events;
    private final JobHandlers handlers;
    private final PrSnapshots snapshots;
    private final PrHeads heads;
    private final CodeFacts code;
    private final ObjectProvider<ReviewRuns> runs;
    private final Optional<String> home;
    private final ObjectProvider<AskSubmitter> asks;

    /**
     * The most {@code INDEX} jobs queued at once from this API (wave M3b review, N21-4): each runs an export and a
     * child JVM, one at a time, so a page that holds the token must not queue them without end.
     */
    static final int MAX_QUEUED_INDEX = 20;

    @Autowired
    public JobsController(
            JobQueue queue,
            JobEventStream events,
            JobHandlers handlers,
            PrSnapshots snapshots,
            PrHeads heads,
            CodeFacts code,
            ObjectProvider<ReviewRuns> runs,
            ObjectProvider<AskSubmitter> asks) {
        this(
                queue,
                events,
                handlers,
                snapshots,
                heads,
                code,
                runs,
                Optional.ofNullable(System.getProperty("user.home")).filter(h -> h.length() > 1),
                asks);
    }

    /** With no review runs: a review's detail sends no denials. */
    public JobsController(
            JobQueue queue,
            JobEventStream events,
            JobHandlers handlers,
            PrSnapshots snapshots,
            PrHeads heads,
            CodeFacts code) {
        this(
                queue,
                events,
                handlers,
                snapshots,
                heads,
                code,
                new StaticListableBeanFactory().getBeanProvider(ReviewRuns.class),
                Optional.empty());
    }

    JobsController(
            JobQueue queue,
            JobEventStream events,
            JobHandlers handlers,
            PrSnapshots snapshots,
            PrHeads heads,
            CodeFacts code,
            ObjectProvider<ReviewRuns> runs,
            Optional<String> home) {
        this(queue, events, handlers, snapshots, heads, code, runs, home, noAsks());
    }

    private JobsController(
            JobQueue queue,
            JobEventStream events,
            JobHandlers handlers,
            PrSnapshots snapshots,
            PrHeads heads,
            CodeFacts code,
            ObjectProvider<ReviewRuns> runs,
            Optional<String> home,
            ObjectProvider<AskSubmitter> asks) {
        this.asks = asks;
        this.queue = queue;
        this.events = events;
        this.handlers = handlers;
        this.snapshots = snapshots;
        this.heads = heads;
        this.code = code;
        this.runs = runs;
        this.home = home;
    }

    private static ObjectProvider<AskSubmitter> noAsks() {
        return new StaticListableBeanFactory().getBeanProvider(AskSubmitter.class);
    }

    /** Jobs, newest first. */
    @GetMapping
    public List<JobJson> list(
            @RequestParam(required = false) @Nullable Integer pr,
            @RequestParam(required = false) @Nullable String status,
            @RequestParam(defaultValue = "100") int limit) {
        if (pr != null && pr < 1) {
            throw ApiProblems.badRequest("pr must be at least 1");
        }
        if (limit < 1 || limit > 500) {
            throw ApiProblems.badRequest("limit must be between 1 and 500");
        }
        JobFilter filter = new JobFilter(
                pr == null ? OptionalInt.empty() : OptionalInt.of(pr),
                Optional.ofNullable(status).map(JobsController::status));
        return queue.latest(filter, limit).stream().map(JobJson::of).toList();
    }

    /** The problem code of an {@code EXPLAIN} posted here: it starts only through its own API (AI-9). */
    public static final String EXPLAIN_VIA_PR_API = "EXPLAIN_VIA_PR_API";

    /**
     * Enqueues a job, 202. An identical job (type, PR, head and params) that is still queued or running is
     * returned instead, 200, as the queue reports it. Types without a registered handler are refused with the
     * problem code {@code NO_HANDLER}, and an {@code EXPLAIN} with {@code EXPLAIN_VIA_PR_API}.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JobJson> create(@RequestBody NewJob body) {
        if (body.type() == JobType.EXPLAIN) {
            // An explanation costs money and runs only on a request its own API binds to its job (AI-9)
            throw ApiProblems.coded(
                    HttpStatus.BAD_REQUEST,
                    EXPLAIN_VIA_PR_API,
                    "Start an explanation with POST /api/prs/{n}/explain, not as a job");
        }
        AskSubmitter ask = asks.getIfAvailable();
        if (body.type() == JobType.ASK && ask != null) {
            // A reply costs money: the limits of a thread's Send, which pins it to the PR's latest synced head (THR-5)
            NewJobs.toRequest(body, snapshots);
            Enqueued enqueued = ask.submit(
                    Optional.ofNullable(body.pr()),
                    Optional.ofNullable(body.head()),
                    NewJobs.canonical(body.params() == null ? Map.of() : body.params()));
            return ResponseEntity.status(enqueued.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                    .body(JobJson.of(enqueued.job()));
        }
        EnqueueRequest request = NewJobs.toRequest(body, snapshots);
        if (handlers.handler(request.type()).isEmpty()) {
            throw ApiProblems.noHandler(request.type());
        }
        Enqueued enqueued;
        if (request.type() == JobType.INDEX) {
            enqueued = submitIndex(request);
        } else {
            try {
                enqueued = queue.submit(request);
            } catch (JobRefusedException e) {
                throw ApiProblems.coded(HttpStatus.CONFLICT, e.code(), String.valueOf(e.getMessage()));
            }
        }
        HttpStatus status = enqueued.created() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(JobJson.of(enqueued.job()));
    }

    /** INDEX jobs this API queued, while they may still be queued: only these count against the cap (F22-3). */
    private final Set<JobId> apiIndexJobs = new HashSet<>();

    /**
     * An {@code INDEX} job's head must be a commit a synced PR pinned, or one with an index run (master's tip, which
     * the nightly indexed, to index again), as the code endpoints read only those: {@code INDEX_NOT_PINNED} (400)
     * otherwise, and {@code INDEX_BUSY} (503) when the index is too busy to say. At most {@link #MAX_QUEUED_INDEX}
     * that this API queued wait at once, {@code INDEX_QUEUE_FULL} (409) beyond, unless the same job is queued
     * already, which the queue answers with (wave M3b review, N21-4). Jobs the syncs and the nightly queued do not
     * count, and the count and the submit are one step, so parallel posts can't pass it together (wave UXa review,
     * F22-3).
     */
    private Enqueued submitIndex(EnqueueRequest request) {
        Optional<CommitSha> commit = PrHeads.sha(request.headSha());
        if (commit.isEmpty()) {
            throw ApiProblems.coded(HttpStatus.BAD_REQUEST, "INDEX_NOT_PINNED", "an INDEX job needs head");
        }
        if (!heads.isPinned(commit.get()) && indexStatus(commit.get()).isEmpty()) {
            throw ApiProblems.coded(
                    HttpStatus.BAD_REQUEST,
                    "INDEX_NOT_PINNED",
                    "Not a commit a synced PR pinned or one with an index run: "
                            + commit.get().hex());
        }
        synchronized (apiIndexJobs) {
            List<Job> queued = queue.list(JobFilter.byStatus(JobStatus.QUEUED)).stream()
                    .filter(j -> j.type() == JobType.INDEX)
                    .toList();
            Set<JobId> stillQueued = new HashSet<>();
            queued.forEach(j -> stillQueued.add(j.id()));
            apiIndexJobs.retainAll(stillQueued);
            boolean same = queued.stream()
                    .anyMatch(j -> j.headSha().equals(Optional.of(request.headSha()))
                            && j.params().equals(request.params()));
            if (!same && apiIndexJobs.size() >= MAX_QUEUED_INDEX) {
                throw ApiProblems.coded(
                        HttpStatus.CONFLICT,
                        "INDEX_QUEUE_FULL",
                        apiIndexJobs.size() + " index jobs queued from here are waiting already, the most this API"
                                + " queues. Try again once some ran");
            }
            Enqueued enqueued = queue.submit(request);
            if (enqueued.created()) {
                apiIndexJobs.add(enqueued.job().id());
            }
            return enqueued;
        }
    }

    /** The commit's index state, a 503 {@code INDEX_BUSY} when the index is too busy to say. */
    private Optional<IndexStatus> indexStatus(CommitSha commit) {
        try {
            return code.status(commit);
        } catch (IndexBusyException e) {
            throw ApiProblems.coded(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "INDEX_BUSY",
                    "The code index is too busy to say whether " + commit.hex() + " has an index run. Try again"
                            + " shortly");
        }
    }

    @GetMapping("/{id}")
    public JobDetail get(@PathVariable("id") String id) {
        Job job = find(id);
        List<JobJson.Event> recent = events.latest(job.id(), RECENT_EVENTS).stream()
                .map(JobJson.Event::of)
                .toList();
        return JobDetail.of(
                        job,
                        params(job.params()),
                        stages(job, handlers.stages(job.type()), queue.stages(job.id())),
                        recent,
                        outcome(job, recent))
                .with(runCounts(job), denials(job));
    }

    /**
     * An agent's run counted over all its step events, read by type, so a finished run's header is whole (wave UXb
     * review, U7-2). Other jobs have none.
     */
    Optional<RunCounts> runCounts(Job job) {
        if (!job.type().isAi()) {
            return Optional.empty();
        }
        return Optional.of(RunCounts.of(events.ofTypes(job.id(), RunCounts.STEP_TYPES, RunCounts.MAX_EVENTS)));
    }

    /** A review's permission denials, every call's (wave UXb review, U7-5). Other jobs send none. */
    Optional<List<DenialJson>> denials(Job job) {
        ReviewRuns reviewRuns = runs.getIfAvailable();
        if (job.type() != JobType.REVIEW || reviewRuns == null) {
            return Optional.empty();
        }
        return Optional.of(reviewRuns.denials(job.id()).stream()
                .map(d -> DenialJson.of(d, home))
                .toList());
    }

    /**
     * The handler's own account of how the job ended ({@code JobDetail.outcome}). A review's {@code review-outcome}
     * names its export already. Until it has one, a review says how the export it ran first ended, or why it was
     * skipped (wave M2c review, F13-2), read by its type when the latest events do not have it: the export runs
     * before {@code claude}, whose calls push it out of them however many are read (wave UXa review, UX4-7).
     */
    Optional<String> outcome(Job job, List<JobJson.Event> recent) {
        if (job.type() != JobType.REVIEW) {
            return JobDetail.outcome(recent);
        }
        Optional<String> review = latest(recent, Set.of(REVIEW_OUTCOME));
        if (review.isPresent() && review.get().contains(EXPORT_PART)) {
            return review;
        }
        // No outcome yet, or the outcome of a resumed attempt, which runs no export of its own: the export the
        // review ran first is named all the same (F17-4)
        List<JobJson.Event> export = recent;
        if (latestEvent(recent, EXPORT_EVENTS).isEmpty() && recent.size() >= RECENT_EVENTS) {
            export = events.ofTypes(job.id(), EXPORT_EVENTS, 1).stream()
                    .map(JobJson.Event::of)
                    .toList();
        }
        Optional<String> exported = latestEvent(export, EXPORT_EVENTS)
                .map(e -> EXPORT_PREFIX + (e.type().equals(EXPORT_SKIPPED) ? "skipped: " : "") + e.summary());
        if (review.isEmpty()) {
            return exported;
        }
        return Optional.of(review.get() + exported.map(e -> " | " + e).orElse(""));
    }

    /** How a review's outcome joins its export, as {@code ReviewOutcome.describe} writes it. */
    static final String EXPORT_PART = " | export before the review: ";

    static final String REVIEW_OUTCOME = "review-outcome";
    static final String EXPORT_OUTCOME = "export-outcome";
    static final String EXPORT_SKIPPED = "export-skipped";
    private static final Set<String> EXPORT_EVENTS = Set.of(EXPORT_OUTCOME, EXPORT_SKIPPED);

    /** How a review's outcome names its export, as {@code ReviewOutcome.describe} does after the review's own. */
    static final String EXPORT_PREFIX = "export before the review: ";

    private static Optional<String> latest(List<JobJson.Event> events, Set<String> types) {
        return latestEvent(events, types).map(JobJson.Event::summary);
    }

    private static Optional<JobJson.Event> latestEvent(List<JobJson.Event> events, Set<String> types) {
        return events.reversed().stream().filter(e -> types.contains(e.type())).findFirst();
    }

    /** Cancels a queued or running job, 202. A finished job can't be cancelled, 409. */
    @PostMapping("/{id}/cancel")
    public ResponseEntity<JobJson> cancel(@PathVariable("id") String id) {
        Job job = find(id);
        if (!queue.cancel(job.id())) {
            throw ApiProblems.conflict("Job " + id + " is " + current(job).status() + " and can't be cancelled");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(JobJson.of(current(job)));
    }

    /**
     * Resumes an interrupted or budget-exceeded AI job, 202. Deterministic jobs resume by themselves after a
     * restart, so they are refused, 409, as is any AI job while no handler runs its type (WF-2 adds REVIEW).
     */
    @PostMapping("/{id}/resume")
    public ResponseEntity<JobJson> resume(@PathVariable("id") String id) {
        Job job = find(id);
        if (!job.type().isAi()) {
            throw ApiProblems.conflict(job.type() + " jobs are not resumed by hand, only AI jobs are");
        }
        if (handlers.handler(job.type()).isEmpty()) {
            throw ApiProblems.noHandlerToResume(job.type());
        }
        if (!queue.resume(job.id())) {
            throw ApiProblems.conflict("Job " + id + " is " + current(job).status() + " and can't resume");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(JobJson.of(current(job)));
    }

    /** The reason a dismiss from the UI records, after {@code DISMISSED: } in the job's error. */
    static final String DISMISSED_BY_USER = "dismissed by the user, so it will not be resumed";

    /**
     * Dismisses a stopped job, 202 (wave M2c review, F13-5): a {@code BUDGET_EXCEEDED} or {@code INTERRUPTED} job
     * ends {@code CANCELLED} for good, so a review that held the export no longer does. Any other job, or one whose
     * handler runs again, is a 409.
     */
    @PostMapping("/{id}/dismiss")
    public ResponseEntity<JobJson> dismiss(@PathVariable("id") String id) {
        Job job = find(id);
        if (!queue.dismiss(job.id(), DISMISSED_BY_USER)) {
            throw ApiProblems.conflict("Job " + id + " is " + current(job).status()
                    + " and can't be dismissed: only a stopped job (BUDGET_EXCEEDED or INTERRUPTED) can");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(JobJson.of(current(job)));
    }

    private Job find(String id) {
        if (!Ulid.isValid(id)) {
            throw ApiProblems.notFound("No job " + id);
        }
        return queue.findById(JobId.of(id)).orElseThrow(() -> ApiProblems.notFound("No job " + id));
    }

    private Job current(Job job) {
        return queue.findById(job.id()).orElse(job);
    }

    private static JobStatus status(String value) {
        try {
            return JobStatus.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.badRequest("Unknown status " + value);
        }
    }

    /** The stored params as a JSON object. Params that aren't one are left out. */
    private static Optional<JsonNode> params(String json) {
        try {
            JsonNode node = JSON.readTree(json);
            return node.isObject() ? Optional.of(node) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * The handler's declared stages in order, with what the queue recorded for each, then any recorded stage the
     * handler didn't declare. A stage with no result is {@code running} if it is the first one of a running job,
     * {@code pending} while the job may still reach it, and {@code skipped} once the job has finished.
     */
    static List<Stage> stages(Job job, List<String> declared, List<StageResult> recorded) {
        Map<String, StageResult> byName = new HashMap<>();
        recorded.forEach(r -> byName.put(r.stage(), r));
        List<Stage> stages = new ArrayList<>();
        boolean runningMarked = false;
        for (String name : declared) {
            StageResult result = byName.remove(name);
            if (result != null) {
                stages.add(Stage.of(result));
            } else if (job.status() == JobStatus.RUNNING && !runningMarked) {
                stages.add(new Stage(name, "running", Optional.empty(), Optional.empty()));
                runningMarked = true;
            } else {
                String status = job.status().isTerminal() ? "skipped" : "pending";
                stages.add(new Stage(name, status, Optional.empty(), Optional.empty()));
            }
        }
        recorded.stream()
                .filter(r -> byName.containsKey(r.stage()))
                .map(Stage::of)
                .forEach(stages::add);
        return stages;
    }

    /** The contract's {@code StageResult}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Stage(String stage, String status, Optional<String> error, Optional<Long> durationMs) {
        static Stage of(StageResult result) {
            String status = "SUCCEEDED".equals(result.status()) ? "succeeded" : "failed";
            return new Stage(
                    result.stage(), status, result.error(), result.duration().map(d -> d.toMillis()));
        }
    }

    /** The contract's {@code JobDetail.permissionDenials} item: the tool, its input cleaned and cut, flagged or not. */
    public record DenialJson(String tool, String input, boolean flagged) {
        /** The most a denied call's input shows, in UTF-8 bytes. */
        static final int INPUT_BYTES = 1_024;

        static DenialJson of(ReviewRuns.Denial denial, Optional<String> home) {
            String input = Credentials.hide(
                    denial.toolInputJson().length() > 4 * INPUT_BYTES
                            ? denial.toolInputJson().substring(0, 4 * INPUT_BYTES)
                            : denial.toolInputJson());
            if (home.isPresent()) {
                input = input.replace(home.get(), "~");
            }
            return new DenialJson(
                    UntrustedText.cleanUtf8(denial.toolName(), TraceSlices.NAME_BYTES),
                    UntrustedText.cleanUtf8(input, INPUT_BYTES),
                    denial.flagged());
        }
    }

    /** The contract's {@code JobDetail}: the {@code Job} fields and the run details. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record JobDetail(
            String id,
            JobType type,
            OptionalInt pr,
            Optional<String> head,
            JobStatus status,
            String priority,
            int attempt,
            Instant createdAt,
            Optional<Instant> startedAt,
            Optional<Instant> finishedAt,
            Optional<String> error,
            Optional<BigDecimal> costUsd,
            Optional<JsonNode> params,
            Optional<String> sessionId,
            Optional<String> model,
            Optional<String> effort,
            Optional<String> cliVersion,
            Optional<String> skillSha256,
            OptionalLong tokens,
            OptionalInt turns,
            List<Stage> stages,
            List<JobJson.Event> recentEvents,
            Optional<String> outcome,
            Optional<RunCounts> runCounts,
            Optional<List<DenialJson>> permissionDenials,
            OptionalLong runMs,
            OptionalLong sleptMs) {

        static JobDetail of(
                Job job,
                Optional<JsonNode> params,
                List<Stage> stages,
                List<JobJson.Event> recentEvents,
                Optional<String> outcome) {
            JobJson summary = JobJson.of(job);
            return new JobDetail(
                    summary.id(),
                    summary.type(),
                    summary.pr(),
                    summary.head(),
                    summary.status(),
                    summary.priority(),
                    summary.attempt(),
                    summary.createdAt(),
                    summary.startedAt(),
                    summary.finishedAt(),
                    summary.error(),
                    summary.costUsd(),
                    params,
                    job.sessionId(),
                    summary.model(),
                    summary.effort(),
                    job.cliVersion(),
                    job.skillHash(),
                    summary.tokens(),
                    summary.turns(),
                    stages,
                    recentEvents,
                    outcome,
                    Optional.empty(),
                    Optional.empty(),
                    summary.runMs(),
                    summary.sleptMs());
        }

        /** This detail with the run's counts and its permission denials. */
        JobDetail with(Optional<RunCounts> counts, Optional<List<DenialJson>> denials) {
            return new JobDetail(
                    id,
                    type,
                    pr,
                    head,
                    status,
                    priority,
                    attempt,
                    createdAt,
                    startedAt,
                    finishedAt,
                    error,
                    costUsd,
                    params,
                    sessionId,
                    model,
                    effort,
                    cliVersion,
                    skillSha256,
                    tokens,
                    turns,
                    stages,
                    recentEvents,
                    outcome,
                    counts,
                    denials,
                    runMs,
                    sleptMs);
        }

        /**
         * The handler's own account of how the job ended: the summary of its latest {@code export-outcome} or
         * {@code review-outcome} event. For an export it says what was written and which edits lapsed (W-2).
         */
        static Optional<String> outcome(List<JobJson.Event> events) {
            return events.reversed().stream()
                    .filter(e -> e.type().endsWith("-outcome"))
                    .map(JobJson.Event::summary)
                    .findFirst();
        }
    }
}
