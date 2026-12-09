package dev.joao.skeptic.workflows.internal.review;

import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.stream.ResultEvent;
import dev.joao.skeptic.ai.stream.StartupAssertions.AssertionFailure;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.workflows.review.ReviewOutcome;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/** The review tables of {@code V003__review.sql}, {@code V006__review_model_effort.sql} and {@code V007}. */
public final class ReviewRunRepository implements ReviewRuns {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcClient jdbc;
    private final FindingQuery findings;

    /** @param findings where each job's submitted findings are read: the findings store records them by job */
    public ReviewRunRepository(DataSource dataSource, FindingQuery findings) {
        this.jdbc = JdbcClient.create(dataSource);
        this.findings = findings;
    }

    /** Usage tokens read: input plus cache writes and reads. */
    public static int tokensIn(Optional<ResultEvent.Usage> usage) {
        return usage.map(u -> u.inputTokens() + u.cacheCreationInputTokens() + u.cacheReadInputTokens())
                .orElse(0);
    }

    public static int tokensOut(Optional<ResultEvent.Usage> usage) {
        return usage.map(ResultEvent.Usage::outputTokens).orElse(0);
    }

    public void start(
            JobId job,
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            Path runDirectory,
            Optional<String> reviewName,
            Optional<String> previousSha256,
            String model,
            String effort,
            Instant at) {
        jdbc.sql("""
                        INSERT INTO review_run (job_id, pr, head_sha, merge_base, run_dir, review_name, previous_sha256,
                            model, effort, status, started_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(job.value())
                .param(pr.value())
                .param(head.hex())
                .param(mergeBase.hex())
                .param(runDirectory.toString())
                .param(reviewName.orElse(null))
                .param(previousSha256.orElse(null))
                .param(model)
                .param(effort)
                .param(JobStatus.RUNNING.name())
                .param(at.toString())
                .update();
    }

    /** A resumed job runs again. */
    public void markRunning(JobId job) {
        jdbc.sql("UPDATE review_run SET status = ?, reason_code = NULL, reason = NULL, finished_at = NULL"
                        + " WHERE job_id = ?")
                .param(JobStatus.RUNNING.name())
                .param(job.value())
                .update();
    }

    /**
     * Stores the session id as soon as {@code system/init} reports it, so a run the app never saw end can still be
     * resumed (W3). The call's own row is written when the call ends.
     */
    public void recordSession(JobId job, String sessionId) {
        jdbc.sql("UPDATE review_run SET session_id = ? WHERE job_id = ?")
                .param(sessionId)
                .param(job.value())
                .update();
    }

    /** The run directories of the runs still {@code RUNNING}: at start-up, the runs the last process left. */
    public List<Path> runningRunDirectories() {
        return jdbc.sql("SELECT run_dir FROM review_run WHERE status = ? ORDER BY job_id")
                .param(JobStatus.RUNNING.name())
                .query((rs, row) -> Path.of(rs.getString("run_dir")))
                .list();
    }

    /**
     * Marks every {@code RUNNING} run {@code INTERRUPTED}. Called once at start-up, before any review can run, so a
     * {@code RUNNING} row is one the previous process never finished.
     *
     * @return how many runs were marked
     */
    public int markRunningInterrupted(String reason, Instant at) {
        return jdbc.sql("UPDATE review_run SET status = ?, reason_code = ?, reason = ?, finished_at = ?"
                        + " WHERE status = ?")
                .param(JobStatus.INTERRUPTED.name())
                .param("APP_STOPPED")
                .param(reason)
                .param(at.toString())
                .param(JobStatus.RUNNING.name())
                .update();
    }

    public int nextCallSeq(JobId job) {
        Integer max = jdbc.sql("SELECT MAX(seq) FROM review_call WHERE job_id = ?")
                .param(job.value())
                .query((rs, row) -> {
                    int value = rs.getInt(1);
                    return rs.wasNull() ? 0 : value;
                })
                .single();
        return max + 1;
    }

    /** Stores one call with its denials and canary hits, and adds its cost to the job. */
    public void recordCall(JobId job, int seq, String kind, RunOutcome outcome) {
        ArrayNode failures = JSON.createArrayNode();
        for (AssertionFailure f : outcome.assertionFailures()) {
            failures.addObject().put("code", f.code()).put("message", f.message());
        }
        jdbc.sql("""
                        INSERT INTO review_call (job_id, seq, kind, status, reason_code, reason, session_id, cost_usd,
                            turns, tokens_in, tokens_out, exit_code, assertion_failures_json)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(job.value())
                .param(seq)
                .param(kind)
                .param(outcome.status().name())
                .param(outcome.reasonCode().orElse(null))
                .param(outcome.reasonMessage().orElse(null))
                .param(outcome.sessionId().orElse(null))
                .param(outcome.callCostUsd())
                .param(outcome.turns())
                .param(tokensIn(outcome.usage()))
                .param(tokensOut(outcome.usage()))
                .param(outcome.exitCode().orElse(null))
                .param(JSON.writeValueAsString(failures))
                .update();
        int position = 0;
        for (RunOutcome.Denial d : outcome.permissionDenials()) {
            jdbc.sql("""
                            INSERT INTO review_denial (job_id, call_seq, position, tool_name, tool_use_id,
                                tool_input_json, category, flagged)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .param(job.value())
                    .param(seq)
                    .param(position++)
                    .param(d.toolName())
                    .param(d.toolUseId())
                    .param(d.toolInputJson())
                    .param(d.category().name())
                    .param(d.flagged() ? 1 : 0)
                    .update();
        }
        position = 0;
        for (RunOutcome.CanaryHit h : outcome.canaryHits()) {
            jdbc.sql("""
                            INSERT INTO review_canary_hit (job_id, call_seq, position, at, phase, fatal)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """)
                    .param(job.value())
                    .param(seq)
                    .param(position++)
                    .param(h.at().toString())
                    .param(h.phase().name())
                    .param(h.fatal() ? 1 : 0)
                    .update();
        }
        jdbc.sql("""
                        UPDATE review_run SET cost_usd = cost_usd + ?,
                            session_id = COALESCE(?, session_id),
                            session_cost_usd = CASE WHEN ? > session_cost_usd THEN ? ELSE session_cost_usd END
                        WHERE job_id = ?
                        """)
                .param(outcome.callCostUsd())
                .param(outcome.sessionId().orElse(null))
                .param(outcome.reportedCostUsd())
                .param(outcome.reportedCostUsd())
                .param(job.value())
                .update();
    }

    public void recordSkillHash(JobId job, String sha256) {
        jdbc.sql("UPDATE review_run SET skill_sha256 = ? WHERE job_id = ?")
                .param(sha256)
                .param(job.value())
                .update();
    }

    public void recordLint(JobId job, String output) {
        jdbc.sql("UPDATE review_run SET lint_output = ? WHERE job_id = ?")
                .param(output)
                .param(job.value())
                .update();
    }

    public void recordConflict(JobId job, String threeWayDiff) {
        jdbc.sql("UPDATE review_run SET conflict_diff = ? WHERE job_id = ?")
                .param(threeWayDiff)
                .param(job.value())
                .update();
    }

    public void recordPromotion(JobId job, Path target, String sha256) {
        jdbc.sql("UPDATE review_run SET promoted_path = ?, promoted_sha256 = ? WHERE job_id = ?")
                .param(target.toString())
                .param(sha256)
                .param(job.value())
                .update();
    }

    /** The findings store took the promoted file (V007). */
    public void recordMerged(JobId job, Instant at) {
        jdbc.sql("UPDATE review_run SET merged_at = ? WHERE job_id = ?")
                .param(at.toString())
                .param(job.value())
                .update();
    }

    /** The promotion the run was about to make never happened: a refused promotion, or a start that found the
     * file as the run read it (F9-3). */
    public void clearPromotion(JobId job) {
        jdbc.sql("UPDATE review_run SET promoted_path = NULL, promoted_sha256 = NULL WHERE job_id = ?")
                .param(job.value())
                .update();
    }

    /**
     * The promoted file changed before its merge ran again: it is left alone from now on (F9-3), and the run ended
     * {@code NEEDS_ATTENTION}, so it is never resumable again (wave M2c review): its resume would conflict with the
     * file.
     */
    public void recordSuperseded(JobId job, String reason, Instant at) {
        jdbc.sql("""
                        UPDATE review_run SET superseded_at = ?, status = ?, reason_code = ?, reason = ?,
                            finished_at = COALESCE(finished_at, ?)
                        WHERE job_id = ?
                        """)
                .param(at.toString())
                .param(JobStatus.NEEDS_ATTENTION.name())
                .param("PROMOTED_FILE_CHANGED")
                .param(reason)
                .param(at.toString())
                .param(job.value())
                .update();
    }

    /** The start-up merged the run's promoted file: the run ended as a success, and is not resumed (F9-3). */
    public void recordMergedAtStart(JobId job, Instant at) {
        jdbc.sql("""
                        UPDATE review_run SET status = ?, reason_code = ?, reason = ?,
                            finished_at = COALESCE(finished_at, ?)
                        WHERE job_id = ?
                        """)
                .param(JobStatus.SUCCEEDED.name())
                .param("MERGED_AT_START")
                .param("the promoted review file was merged when Skeptic next started")
                .param(at.toString())
                .param(job.value())
                .update();
    }

    /** Runs whose review file was promoted but never merged, and not superseded since, oldest first. */
    public List<JobId> promotedNotMerged() {
        return jdbc.sql("""
                        SELECT job_id FROM review_run
                        WHERE promoted_path IS NOT NULL AND merged_at IS NULL AND superseded_at IS NULL
                        ORDER BY started_at, job_id
                        """)
                .query((rs, row) -> JobId.of(rs.getString("job_id")))
                .list();
    }

    public void finish(JobId job, ReviewOutcome outcome, Instant at) {
        jdbc.sql("UPDATE review_run SET status = ?, reason_code = ?, reason = ?, finished_at = ? WHERE job_id = ?")
                .param(outcome.status().name())
                .param(outcome.reasonCode().orElse(null))
                .param(outcome.reason().orElse(null))
                .param(at.toString())
                .param(job.value())
                .update();
    }

    @Override
    public Optional<ReviewRun> latest(PrNumber pr) {
        return jdbc.sql("SELECT * FROM review_run WHERE pr = ? ORDER BY job_id DESC LIMIT 1")
                .param(pr.value())
                .query(ReviewRunRepository::run)
                .optional();
    }

    @Override
    public Optional<ReviewRun> find(JobId job) {
        return jdbc.sql("SELECT * FROM review_run WHERE job_id = ?")
                .param(job.value())
                .query(ReviewRunRepository::run)
                .optional();
    }

    @Override
    public List<Call> calls(JobId job) {
        return jdbc.sql("SELECT * FROM review_call WHERE job_id = ? ORDER BY seq")
                .param(job.value())
                .query((rs, row) -> new Call(
                        rs.getInt("seq"),
                        rs.getString("kind"),
                        rs.getString("status"),
                        optional(rs.getString("reason_code")),
                        optional(rs.getString("reason")),
                        optional(rs.getString("session_id")),
                        rs.getDouble("cost_usd"),
                        rs.getInt("turns"),
                        rs.getInt("tokens_in"),
                        rs.getInt("tokens_out"),
                        exitCode(rs),
                        rs.getString("assertion_failures_json")))
                .list();
    }

    @Override
    public List<Denial> denials(JobId job) {
        return jdbc.sql("SELECT * FROM review_denial WHERE job_id = ? ORDER BY call_seq, position")
                .param(job.value())
                .query((rs, row) -> new Denial(
                        rs.getInt("call_seq"),
                        rs.getString("tool_name"),
                        rs.getString("tool_use_id"),
                        rs.getString("tool_input_json"),
                        RunOutcome.Denial.Category.valueOf(rs.getString("category")),
                        rs.getInt("flagged") == 1))
                .list();
    }

    @Override
    public List<CanaryHit> canaryHits(JobId job) {
        return jdbc.sql("SELECT * FROM review_canary_hit WHERE job_id = ? ORDER BY call_seq, position")
                .param(job.value())
                .query((rs, row) -> new CanaryHit(
                        rs.getInt("call_seq"),
                        Instant.parse(rs.getString("at")),
                        RunOutcome.CanaryHit.Phase.valueOf(rs.getString("phase")),
                        rs.getInt("fatal") == 1))
                .list();
    }

    @Override
    public List<FindingSubmission> submissions(JobId job) {
        return findings.submissions(job);
    }

    private static ReviewRun run(ResultSet rs, int row) throws SQLException {
        String finished = rs.getString("finished_at");
        String promoted = rs.getString("promoted_path");
        return new ReviewRun(
                JobId.of(rs.getString("job_id")),
                PrNumber.of(rs.getInt("pr")),
                CommitSha.of(rs.getString("head_sha")),
                CommitSha.of(rs.getString("merge_base")),
                Path.of(rs.getString("run_dir")),
                optional(rs.getString("skill_sha256")),
                optional(rs.getString("review_name")),
                optional(rs.getString("previous_sha256")),
                optional(rs.getString("model")),
                optional(rs.getString("effort")),
                optional(rs.getString("session_id")),
                rs.getDouble("session_cost_usd"),
                rs.getDouble("cost_usd"),
                JobStatus.valueOf(rs.getString("status")),
                optional(rs.getString("reason_code")),
                optional(rs.getString("reason")),
                optional(rs.getString("lint_output")),
                optional(rs.getString("conflict_diff")),
                promoted == null ? Optional.empty() : Optional.of(Path.of(promoted)),
                optional(rs.getString("promoted_sha256")),
                Instant.parse(rs.getString("started_at")),
                finished == null ? Optional.empty() : Optional.of(Instant.parse(finished)));
    }

    private static Optional<Integer> exitCode(ResultSet rs) throws SQLException {
        int value = rs.getInt("exit_code");
        return rs.wasNull() ? Optional.empty() : Optional.of(value);
    }

    private static Optional<String> optional(@Nullable String value) {
        return Optional.ofNullable(value);
    }
}
