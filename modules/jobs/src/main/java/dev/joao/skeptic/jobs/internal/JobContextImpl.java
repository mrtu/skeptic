package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Job context implementation. Thread-safe.
 */
final class JobContextImpl implements JobContext {

    private final JobId jobId;
    private final OptionalInt prNumber;
    private final String headSha;
    private final String jobType;
    private final String dedupKey;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Optional<BigDecimal> remainingBudget;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final AtomicBoolean outcomeReached = new AtomicBoolean(false);
    private final Map<String, String> stageResults = new ConcurrentHashMap<>();
    private final long startNanos;
    private final Duration sleptAtStart;
    private final AtomicBoolean runTimeRecorded = new AtomicBoolean(false);
    private final ReentrantLock runTimeLock = new ReentrantLock();

    /**
     * @param startNanos the monotonic reading when the attempt started
     * @param sleptAtStart how long the Mac had slept, all told, when the attempt started
     */
    JobContextImpl(
            Job job,
            DataSource dataSource,
            Clock clock,
            Optional<BigDecimal> remainingBudget,
            long startNanos,
            Duration sleptAtStart) {
        this.startNanos = startNanos;
        this.sleptAtStart = sleptAtStart;
        this.jobId = job.id();
        this.prNumber = job.prNumber();
        this.headSha = job.headSha().orElse("");
        this.jobType = job.type().name();
        this.dedupKey = JobQueueImpl.dedupKey(job);
        this.jdbc = JdbcClient.create(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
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
    public boolean isShuttingDown() {
        return shuttingDown.get();
    }

    @Override
    public void outcomeReached() {
        outcomeReached.set(true);
    }

    /** Whether the handler said it reached an outcome of its own, which a shutdown's INTERRUPTED doesn't hide. */
    boolean hasReachedOutcome() {
        return outcomeReached.get();
    }

    /** The queue is closing: the flag is set before the cancel, so a handler that sees the cancel sees it too. */
    void shutDown() {
        shuttingDown.set(true);
        cancelled.set(true);
    }

    /** The monotonic reading when this attempt started. */
    long startNanos() {
        return startNanos;
    }

    /** How long the Mac had slept, all told, when this attempt started. */
    Duration sleptAtStart() {
        return sleptAtStart;
    }

    /** Marks this attempt's run time as written to the row. True the first time only. */
    boolean markRunTimeRecorded() {
        return runTimeRecorded.compareAndSet(false, true);
    }

    /** Undoes {@link #markRunTimeRecorded()} when the transaction that wrote the run time did not commit. */
    void unmarkRunTimeRecorded() {
        runTimeRecorded.set(false);
    }

    /**
     * Held while the attempt's run time is written with its flag, and while a read adds the live run time, so a read
     * sees either the row without this attempt and the flag unset, or both written (FIX-32).
     */
    ReentrantLock runTimeLock() {
        return runTimeLock;
    }

    /** Whether this attempt's run time is in the row already. */
    boolean isRunTimeRecorded() {
        return runTimeRecorded.get();
    }

    /** The job's type, as {@code JobType.name()}. */
    String typeName() {
        return jobType;
    }

    /** The job's deduplication key: type, PR, head and params hash. */
    String dedupKey() {
        return dedupKey;
    }

    @Override
    public Optional<BigDecimal> remainingBudget() {
        return remainingBudget;
    }

    @Override
    public void recordCost(BigDecimal cost, int tokensIn, int tokensOut, int turns, Duration duration) {
        transactions.executeWithoutResult(status -> {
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
            // The job's total so far: an attempt after a resume replaces the row, it doesn't add a second one
            if (prNumber.isPresent()) {
                jdbc.sql("""
                                INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                                VALUES (?, ?, ?, ?, ?, ?)
                                ON CONFLICT (pr_number, head_sha, job_id) DO UPDATE SET
                                    cost_usd = excluded.cost_usd,
                                    recorded_at = excluded.recorded_at
                                """)
                        .param(prNumber.getAsInt())
                        .param(headSha)
                        .param(jobId.value())
                        .param(jobType)
                        .param(cost)
                        .param(clock.instant().toString())
                        .update();
            }
        });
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
