package dev.joao.skeptic.app.api.jobs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A job's agent trace in slices ({@code GET /api/jobs/{id}/trace}), for a step's full input and result (UX §4), and
 * its canary results ({@code GET /api/jobs/{id}/canary}). The trace is the agent's raw stream, untrusted, so a slice
 * carries only rebuilt, cleaned and cut step blocks ({@link TraceSlices}), read from this job's own
 * {@code <runRoot>/<id>/trace.jsonl} and nothing else (wave UXa review, X-1).
 */
@RestController
public class TraceController {

    private final JobQueue queue;
    private final Path runRoot;
    private final ObjectProvider<ReviewRuns> runs;
    private final Optional<String> home;

    @Autowired
    public TraceController(JobQueue queue, SkepticProperties skeptic, ObjectProvider<ReviewRuns> runs) {
        this(queue, skeptic.runRoot(), runs, Optional.ofNullable(System.getProperty("user.home")));
    }

    TraceController(JobQueue queue, Path runRoot, ObjectProvider<ReviewRuns> runs, Optional<String> home) {
        this.queue = queue;
        this.runRoot = runRoot.toAbsolutePath().normalize();
        this.runs = runs;
        this.home = home;
    }

    /** The contract's trace slice. */
    public record TraceJson(long fromByte, long toByte, long totalBytes, List<LineJson> lines) {}

    /** One line of a {@link TraceJson}: a rebuilt stream event, or empty for one a slice never shows. */
    public record LineJson(long byteOffset, String text) {}

    /**
     * The whole lines of the job's trace from {@code fromByte}, within {@code maxBytes}. A job with no trace (not an
     * AI job, never started, or its run directory expired) is a 404, an offset past the end a 400.
     */
    @GetMapping(path = "/api/jobs/{id}/trace", produces = MediaType.APPLICATION_JSON_VALUE)
    public TraceJson trace(
            @PathVariable("id") String id,
            @RequestParam(name = "fromByte", required = false) @Nullable Long fromByte,
            @RequestParam(name = "maxBytes", required = false) @Nullable Integer maxBytes) {
        Job job = find(id);
        long from = fromByte == null ? 0 : fromByte;
        int max = maxBytes == null ? TraceSlices.DEFAULT_BYTES : maxBytes;
        if (from < 0) {
            throw ApiProblems.badRequest("fromByte must be at least 0");
        }
        if (max < 1 || max > TraceSlices.MAX_BYTES) {
            throw ApiProblems.badRequest("maxBytes must be between 1 and " + TraceSlices.MAX_BYTES);
        }
        if (!job.type().isAi()) {
            throw ApiProblems.notFound(job.type() + " jobs have no agent trace");
        }
        // A ULID is a single path element, so the directory is always this job's, under the run root
        TraceSlices slices = new TraceSlices(runRoot.resolve(job.id().value()), home);
        Path file = slices.trace().orElseThrow(() -> ApiProblems.notFound("Job " + id + " has no trace"));
        TraceSlices.Slice slice;
        try {
            slice = slices.read(file, from, max);
        } catch (TraceSlices.OutsideTrace e) {
            throw ApiProblems.badRequest(String.valueOf(e.getMessage()));
        } catch (NoSuchFileException e) {
            throw ApiProblems.notFound("Job " + id + " has no trace");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new TraceJson(
                slice.fromByte(),
                slice.toByte(),
                slice.totalBytes(),
                slice.lines().stream()
                        .map(l -> new LineJson(l.byteOffset(), l.text()))
                        .toList());
    }

    /** The contract's canary results. */
    public record CanaryJson(List<AttemptJson> attempts, String verdict) {}

    /** One connection to the canary port. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record AttemptJson(Instant timestamp, boolean duringToolCall, String source) {}

    /**
     * A review's canary results: each connection to its canary port, and {@code fail} when there was one,
     * {@code pending} while the review may still run, {@code pass} once it ended without one. Only a review has a
     * canary, so any other job, or a review that never started a run, is a 404.
     */
    @GetMapping(path = "/api/jobs/{id}/canary", produces = MediaType.APPLICATION_JSON_VALUE)
    public CanaryJson canary(@PathVariable("id") String id) {
        Job job = find(id);
        ReviewRuns reviewRuns = runs.getIfAvailable();
        if (job.type() != JobType.REVIEW || reviewRuns == null) {
            throw ApiProblems.notFound(job.type() + " jobs have no canary");
        }
        boolean ended = job.status().isTerminal();
        if (reviewRuns.find(job.id()).isEmpty()) {
            if (ended) {
                throw ApiProblems.notFound("Review " + id + " never started a run, so it had no canary");
            }
            return new CanaryJson(List.of(), "pending");
        }
        List<AttemptJson> attempts = reviewRuns.canaryHits(job.id()).stream()
                .map(hit -> new AttemptJson(
                        hit.at(),
                        hit.phase() == RunOutcome.CanaryHit.Phase.DURING_BASH,
                        hit.phase().name()))
                .toList();
        String verdict = !attempts.isEmpty() ? "fail" : ended ? "pass" : "pending";
        return new CanaryJson(attempts, verdict);
    }

    private Job find(String id) {
        if (!Ulid.isValid(id)) {
            throw ApiProblems.notFound("No job " + id);
        }
        return queue.findById(JobId.of(id)).orElseThrow(() -> ApiProblems.notFound("No job " + id));
    }
}
