package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.JobContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Job context implementation. Thread-safe.
 */
final class JobContextImpl implements JobContext {

    private final JobId jobId;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final Optional<BigDecimal> remainingBudget;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final Map<String, String> stageResults = new ConcurrentHashMap<>();

    JobContextImpl(JobId jobId, DataSource dataSource, Clock clock, Optional<BigDecimal> remainingBudget) {
        this.jobId = jobId;
        this.jdbc = JdbcClient.create(dataSource);
        this.clock = clock;
        this.remainingBudget = remainingBudget;
        loadStageResults();
    }

    private void loadStageResults() {
        jdbc.sql("""
                        SELECT stage, payload_json, status
                        FROM stage_result
                        WHERE job_id = ? AND status = 'SUCCEEDED'
                        """)
                .param(jobId.value())
                .query((rs, rowNum) -> {
                    String stage = rs.getString("stage");
                    String payload = rs.getString("payload_json");
                    stageResults.put(stage, payload != null ? payload : "");
                    return "";
                })
                .list();
    }

    @Override
    public void completeStage(String stage, Optional<String> payload) {
        Instant start = clock.instant();
        jdbc.sql("""
                        INSERT INTO stage_result (job_id, stage, status, payload_json, error, duration_ms)
                        VALUES (?, ?, 'SUCCEEDED', ?, NULL, ?)
                        ON CONFLICT (job_id, stage) DO UPDATE SET
                            status = 'SUCCEEDED',
                            payload_json = excluded.payload_json,
                            error = NULL,
                            duration_ms = excluded.duration_ms
                        """)
                .param(jobId.value())
                .param(stage)
                .param(payload.orElse(null))
                .param(Duration.between(start, clock.instant()).toMillis())
                .update();

        stageResults.put(stage, payload.orElse(""));
    }

    @Override
    public Optional<String> resumeData(String stage) {
        String data = stageResults.get(stage);
        return data != null && !data.isEmpty() ? Optional.of(data) : Optional.empty();
    }

    @Override
    public boolean isStageComplete(String stage) {
        return stageResults.containsKey(stage);
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }

    void cancel() {
        cancelled.set(true);
    }

    @Override
    public Optional<BigDecimal> remainingBudget() {
        return remainingBudget;
    }

    @Override
    public void recordCost(BigDecimal cost, int tokensIn, int tokensOut, int turns, Duration duration) {
        jdbc.sql("""
                        UPDATE job
                        SET cost_usd = ?, tokens_in = ?, tokens_out = ?, turns = ?
                        WHERE id = ?
                        """)
                .param(cost)
                .param(tokensIn)
                .param(tokensOut)
                .param(turns)
                .param(jobId.value())
                .update();
    }

    @Override
    public void setSessionId(String sessionId) {
        jdbc.sql("UPDATE job SET session_id = ? WHERE id = ?")
                .param(sessionId)
                .param(jobId.value())
                .update();
    }

    @Override
    public void setModel(String model, String effort) {
        jdbc.sql("UPDATE job SET model = ?, effort = ? WHERE id = ?")
                .param(model)
                .param(effort)
                .param(jobId.value())
                .update();
    }

    @Override
    public void setCliInfo(String cliVersion, String skillHash) {
        jdbc.sql("UPDATE job SET cli_version = ?, skill_hash = ? WHERE id = ?")
                .param(cliVersion)
                .param(skillHash)
                .param(jobId.value())
                .update();
    }

    void recordStageFailed(String stage, String error, Duration duration) {
        jdbc.sql("""
                        INSERT INTO stage_result (job_id, stage, status, payload_json, error, duration_ms)
                        VALUES (?, ?, 'FAILED', NULL, ?, ?)
                        ON CONFLICT (job_id, stage) DO UPDATE SET
                            status = 'FAILED',
                            payload_json = NULL,
                            error = excluded.error,
                            duration_ms = excluded.duration_ms
                        """)
                .param(jobId.value())
                .param(stage)
                .param(error)
                .param(duration.toMillis())
                .update();
    }
}
