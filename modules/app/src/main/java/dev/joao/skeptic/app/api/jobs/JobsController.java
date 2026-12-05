package dev.joao.skeptic.app.api.jobs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.NewJobs.NewJob;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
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

    public JobsController(JobQueue queue, JobEventStream events, JobHandlers handlers, PrSnapshots snapshots) {
        this.queue = queue;
        this.events = events;
        this.handlers = handlers;
        this.snapshots = snapshots;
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
        return queue.list(filter).stream()
                .sorted(NEWEST_FIRST)
                .limit(limit)
                .map(JobJson::of)
                .toList();
    }

    static final Comparator<Job> NEWEST_FIRST = Comparator.comparing(Job::created)
            .thenComparing(j -> j.id().value())
            .reversed();

    /**
     * Enqueues a job, 202. An identical job (type, PR, head and params) that is still queued or running is
     * returned instead, 200. Types without a registered handler are refused.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JobJson> create(@RequestBody NewJob body) {
        EnqueueRequest request = NewJobs.toRequest(body, snapshots);
        if (handlers.handler(request.type()).isEmpty()) {
            throw ApiProblems.badRequest("No handler for " + request.type() + " jobs yet");
        }
        // The queue returns an existing job or a new one. Any job it returns that existed before is a duplicate.
        JobFilter sameScope = request.prNumber().isPresent()
                ? JobFilter.forPr(request.prNumber().getAsInt())
                : JobFilter.all();
        Set<JobId> before = queue.list(sameScope).stream().map(Job::id).collect(Collectors.toSet());
        Job job = queue.enqueue(request);
        HttpStatus status = before.contains(job.id()) ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(JobJson.of(job));
    }

    @GetMapping("/{id}")
    public JobDetail get(@PathVariable("id") String id) {
        Job job = find(id);
        List<JobJson.Event> all =
                events.after(job.id(), 0).stream().map(JobJson.Event::of).toList();
        return JobDetail.of(
                job,
                params(job.params()),
                stages(job, handlers.stages(job.type()), queue.stages(job.id())),
                all.subList(Math.max(0, all.size() - RECENT_EVENTS), all.size()));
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
            throw ApiProblems.conflict("No handler for " + job.type() + " jobs yet, so the job can't resume");
        }
        if (!queue.resume(job.id())) {
            throw ApiProblems.conflict("Job " + id + " is " + current(job).status() + " and can't resume");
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
            OptionalInt tokens,
            OptionalInt turns,
            List<Stage> stages,
            List<JobJson.Event> recentEvents) {

        static JobDetail of(Job job, Optional<JsonNode> params, List<Stage> stages, List<JobJson.Event> recentEvents) {
            JobJson summary = JobJson.of(job);
            OptionalInt tokens = job.tokensIn().isPresent() || job.tokensOut().isPresent()
                    ? OptionalInt.of(job.tokensIn().orElse(0) + job.tokensOut().orElse(0))
                    : OptionalInt.empty();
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
                    job.model(),
                    job.effort(),
                    job.cliVersion(),
                    job.skillHash(),
                    tokens,
                    job.turns(),
                    stages,
                    recentEvents);
        }
    }
}
