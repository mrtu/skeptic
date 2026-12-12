package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.workflows.internal.explain.ExplanationRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * The explanations the user asked for (AI-9, V021): one row per request, keyed by PR, head and plan, older ones kept.
 * The API writes a request, its {@code EXPLAIN} job claims it once, and the job's ending finishes it.
 */
public interface Explanations {
    /** The status of a request no job has claimed yet. */
    String REQUESTED = "REQUESTED";

    /** The request, if there is one with this id. */
    Optional<Stored> find(String id);

    /** The request its job claimed, if any. */
    Optional<Stored> ofJob(JobId job);

    /** The PR's newest request, whatever its head or how it ended. */
    Optional<Stored> latest(PrNumber pr);

    /** The PR's requests, newest first. */
    List<Stored> of(PrNumber pr);

    /**
     * Records the user's request before its job is queued, so the job finds it.
     *
     * @return the stored request
     */
    Stored request(Request request);

    /**
     * Binds the request to the job that will run it, in the job's own transaction ({@code JobQueue.submit} with a
     * binder), so no other job can ever claim it: the job claims only a request bound to it.
     *
     * @throws IllegalStateException when the request is not a {@link #REQUESTED} one bound to no job
     */
    void queued(String id, JobId job);

    /**
     * Removes a request whose job the queue refused, so it never runs. Only a request no job claimed.
     *
     * @return true when it was removed
     */
    boolean withdraw(String id);

    /** The SQLite implementation over {@code skeptic.db}. */
    static Explanations sqlite(DataSource dataSource) {
        return new ExplanationRepository(dataSource);
    }

    /**
     * What the user asked for.
     *
     * @param id the request's id, a ULID, which the job's params name
     * @param head the PR head the explanation is pinned to: the latest synced head when the user asked
     * @param plan the {@code ANALYSE} job whose plan's stories are explained
     * @param model the model the job will run with
     * @param effort the effort the job will run with
     */
    record Request(
            String id,
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            JobId plan,
            String model,
            String effort,
            Instant at) {}

    /**
     * The overlay commit of one module the stories touch, when the run read it.
     *
     * @param module the overlay module
     * @param commit its overlay commit ({@code meta.json} {@code sourceHash}), empty when it had none
     */
    record ModuleCommit(String module, Optional<String> commit) {}

    /**
     * One explanation.
     *
     * @param status {@link #REQUESTED}, {@code RUNNING}, or how it ended as a {@code JobStatus} name
     * @param overlay the modules the stories touch, with their overlay commits when the run read them
     * @param budgetUsd the {@code --max-budget-usd} the call was given, once the job ran
     * @param stories the agent's explanation, empty until it ended with one
     * @param dropped how many summaries and notes {@code submit_explanation} dropped
     * @param refs the citations kept (REF-4, V024), each a ref Skeptic built, numbered as the texts cite them
     * @param refsDropped how many refs and stage-note edges were dropped because they did not resolve
     */
    record Stored(
            String id,
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            JobId plan,
            Optional<JobId> job,
            List<ModuleCommit> overlay,
            String model,
            String effort,
            Optional<BigDecimal> budgetUsd,
            String status,
            Optional<String> reasonCode,
            Optional<String> reason,
            double costUsd,
            int tokensIn,
            int tokensOut,
            int turns,
            List<Explanation.Story> stories,
            int dropped,
            List<String> droppedReasons,
            Instant requestedAt,
            Optional<Instant> startedAt,
            Optional<Instant> finishedAt,
            List<Explanation.Citation> refs,
            int refsDropped) {
        public Stored {
            overlay = List.copyOf(overlay);
            stories = List.copyOf(stories);
            droppedReasons = List.copyOf(droppedReasons);
            refs = List.copyOf(refs);
        }
    }
}
