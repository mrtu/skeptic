package dev.joao.skeptic.workflows.internal.ask;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.workflows.ask.AskRuns;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The {@code ask_run} table of {@code V013__ask_run.sql}. */
public final class AskRunRepository implements AskRuns {
    private final JdbcClient jdbc;

    public AskRunRepository(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /** What a run starts with. */
    public record Start(
            JobId job,
            PrNumber pr,
            FindingKey finding,
            String message,
            CommitSha head,
            CommitSha mergeBase,
            Path runDirectory,
            String model,
            String effort,
            BigDecimal budgetUsd,
            Instant at) {}

    public void start(Start s) {
        jdbc.sql("""
                        INSERT INTO ask_run (job_id, pr, finding_key, message_id, head_sha, merge_base, run_dir, model,
                            effort, budget_usd, status, started_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(s.job().value())
                .param(s.pr().value())
                .param(s.finding().value())
                .param(s.message())
                .param(s.head().hex())
                .param(s.mergeBase().hex())
                .param(s.runDirectory().toString())
                .param(s.model())
                .param(s.effort())
                .param(s.budgetUsd().doubleValue())
                .param(JobStatus.RUNNING.name())
                .param(s.at().toString())
                .update();
    }

    public void recordSession(JobId job, String session) {
        jdbc.sql("UPDATE ask_run SET session_id = ? WHERE job_id = ?")
                .param(session)
                .param(job.value())
                .update();
    }

    /** The call's cost and usage, as the runner reported them. */
    public void recordCall(JobId job, double costUsd, int tokensIn, int tokensOut, int turns) {
        jdbc.sql("UPDATE ask_run SET cost_usd = ?, tokens_in = ?, tokens_out = ?, turns = ? WHERE job_id = ?")
                .param(costUsd)
                .param(tokensIn)
                .param(tokensOut)
                .param(turns)
                .param(job.value())
                .update();
    }

    /** Records how the run ended, once: a row that ended already keeps its ending. */
    public void finish(
            JobId job,
            JobStatus status,
            Optional<String> code,
            Optional<String> reason,
            Optional<String> reply,
            Optional<String> systemMessage,
            Instant at) {
        jdbc.sql("""
                        UPDATE ask_run SET status = ?, reason_code = ?, reason = ?, reply_id = ?, system_message_id = ?,
                            finished_at = ?
                        WHERE job_id = ? AND status = 'RUNNING'
                        """)
                .param(status.name())
                .param(code.orElse(null))
                .param(reason.orElse(null))
                .param(reply.orElse(null))
                .param(systemMessage.orElse(null))
                .param(at.toString())
                .param(job.value())
                .update();
    }

    /** The runs still {@code RUNNING}, oldest first: at start-up, the runs the previous process never finished. */
    public List<AskRun> running() {
        return jdbc.sql("SELECT * FROM ask_run WHERE status = ? ORDER BY started_at, job_id")
                .param(JobStatus.RUNNING.name())
                .query(AskRunRepository::map)
                .list();
    }

    /**
     * What the jobs running on the PR head may still spend that the cost ledger does not hold yet (T4-4): every other
     * ask run still {@code RUNNING} on the head its {@code budget_usd} less the cost it recorded, and every review run
     * still {@code RUNNING} on it {@code reviewGrant} less the cost it recorded. Never below zero for any run.
     *
     * @param self the job asking, never counted
     */
    public BigDecimal reserved(JobId self, PrNumber pr, CommitSha head, BigDecimal reviewGrant) {
        double asks = jdbc.sql("""
                        SELECT COALESCE(SUM(MAX(budget_usd - cost_usd, 0)), 0) FROM ask_run
                        WHERE pr = ? AND head_sha = ? AND status = ? AND job_id <> ?
                        """)
                .param(pr.value())
                .param(head.hex())
                .param(JobStatus.RUNNING.name())
                .param(self.value())
                .query(Double.class)
                .single();
        List<Double> reviews = jdbc.sql("""
                        SELECT cost_usd FROM review_run WHERE pr = ? AND head_sha = ? AND status = ? AND job_id <> ?
                        """)
                .param(pr.value())
                .param(head.hex())
                .param(JobStatus.RUNNING.name())
                .param(self.value())
                .query(Double.class)
                .list();
        BigDecimal reserved = BigDecimal.valueOf(asks);
        for (double spent : reviews) {
            reserved =
                    reserved.add(reviewGrant.subtract(BigDecimal.valueOf(spent)).max(BigDecimal.ZERO));
        }
        return reserved;
    }

    @Override
    public Optional<AskRun> find(JobId job) {
        return jdbc.sql("SELECT * FROM ask_run WHERE job_id = ?")
                .param(job.value())
                .query(AskRunRepository::map)
                .optional();
    }

    @Override
    public List<AskRun> of(FindingKey finding) {
        return jdbc.sql("SELECT * FROM ask_run WHERE finding_key = ? ORDER BY started_at DESC, job_id DESC")
                .param(finding.value())
                .query(AskRunRepository::map)
                .list();
    }

    private static AskRun map(ResultSet rs, int row) throws SQLException {
        String finished = rs.getString("finished_at");
        return new AskRun(
                JobId.of(rs.getString("job_id")),
                PrNumber.of(rs.getInt("pr")),
                FindingKey.of(rs.getString("finding_key")),
                rs.getString("message_id"),
                CommitSha.of(rs.getString("head_sha")),
                CommitSha.of(rs.getString("merge_base")),
                Path.of(rs.getString("run_dir")),
                Optional.ofNullable(rs.getString("session_id")),
                rs.getString("model"),
                rs.getString("effort"),
                BigDecimal.valueOf(rs.getDouble("budget_usd")),
                rs.getDouble("cost_usd"),
                rs.getInt("tokens_in"),
                rs.getInt("tokens_out"),
                rs.getInt("turns"),
                JobStatus.valueOf(rs.getString("status")),
                Optional.ofNullable(rs.getString("reason_code")),
                Optional.ofNullable(rs.getString("reason")),
                Optional.ofNullable(rs.getString("reply_id")),
                Optional.ofNullable(rs.getString("system_message_id")),
                Instant.parse(rs.getString("started_at")),
                finished == null ? Optional.empty() : Optional.of(Instant.parse(finished)));
    }
}
