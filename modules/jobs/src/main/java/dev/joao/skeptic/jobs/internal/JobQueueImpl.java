package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Job queue implementation with deduplication, priorities, two executors, per-PR writer lock,
 * recovery and cost caps (DESIGN §5).
 */
public final class JobQueueImpl implements JobQueue {
    private static final int DETERMINISTIC_WORKERS = 2;

    private static final Logger log = LoggerFactory.getLogger(JobQueueImpl.class);

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final UlidGenerator ulidGenerator;
    private final JobEvents events;
    private final CostLedger costLedger;

    private final Map<JobType, JobHandler> handlers = new HashMap<>();
    private final Map<JobId, JobContextImpl> runningContexts = new ConcurrentHashMap<>();
    private final Map<Integer, Lock> prLocks = new ConcurrentHashMap<>();
    private final Lock queueLock = new ReentrantLock();
    private final Condition workAvailable = queueLock.newCondition();

    private final ExecutorService deterministicExecutor;
    private final ExecutorService aiExecutor;
    private volatile boolean running = false;
    private volatile boolean closed = false;

    public JobQueueImpl(
            DataSource dataSource, Clock clock, UlidGenerator ulidGenerator, JobEvents events, CostLedger costLedger) {
        this.dataSource = dataSource;
        this.jdbc = JdbcClient.create(dataSource);
        this.clock = clock;
        this.ulidGenerator = ulidGenerator;
        this.events = events;
        this.costLedger = costLedger;

        // Create executors immediately (started in start())
        this.deterministicExecutor = Executors.newFixedThreadPool(DETERMINISTIC_WORKERS, r -> {
            Thread t = new Thread(r, "job-deterministic");
            t.setDaemon(true);
            return t;
        });

        this.aiExecutor = Executors.newFixedThreadPool(1, r -> {
            Thread t = new Thread(r, "job-ai");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void registerHandler(JobType type, JobHandler handler) {
        if (running) {
            throw new IllegalStateException("Cannot register handlers after start");
        }
        handlers.put(type, handler);
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        running = true;

        // Perform recovery
        recover();

        // Start polling
        // One poll loop per worker: DESIGN §5.3 runs two deterministic jobs at once
        for (int i = 0; i < DETERMINISTIC_WORKERS; i++) {
            @SuppressWarnings("unused")
            var deterministicFuture = deterministicExecutor.submit(this::pollLoop);
        }
        @SuppressWarnings("unused")
        var aiFuture = aiExecutor.submit(this::pollLoop);
    }

    @Override
    public Job enqueue(EnqueueRequest request) {
        queueLock.lock();
        try {
            String paramsHash = hashParams(request.params());

            // Check for existing job
            Optional<Job> existing = jdbc.sql("""
                            SELECT * FROM job
                            WHERE type = ? AND pr_number IS ? AND head_sha = ? AND params_hash = ?
                                AND status NOT IN ('SUCCEEDED', 'FAILED', 'ABORTED', 'CANCELLED')
                            ORDER BY created_at DESC
                            LIMIT 1
                            """)
                    .param(request.type().name())
                    .param(request.prNumber().isPresent() ? request.prNumber().getAsInt() : null)
                    .param(request.headSha())
                    .param(paramsHash)
                    .query(this::mapJob)
                    .optional();

            if (existing.isPresent()) {
                log.info(
                        "Job {} already exists for type={}, pr={}, head={}, returning existing",
                        existing.get().id(),
                        request.type(),
                        request.prNumber(),
                        request.headSha());
                return existing.get();
            }

            // Create new job
            JobId jobId = JobId.of(ulidGenerator.next());
            Instant now = clock.instant();

            jdbc.sql("""
                            INSERT INTO job (
                                id, type, pr_number, head_sha, params_json, params_hash,
                                status, priority, created_at
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .param(jobId.value())
                    .param(request.type().name())
                    .param(request.prNumber().isPresent() ? request.prNumber().getAsInt() : null)
                    .param(request.headSha())
                    .param(request.params())
                    .param(paramsHash)
                    .param(JobStatus.QUEUED.name())
                    .param(request.priority().value())
                    .param(now.toString())
                    .update();

            events.emit(jobId, "queued", "Job queued");
            log.info(
                    "Enqueued job {} type={} pr={} head={}",
                    jobId,
                    request.type(),
                    request.prNumber(),
                    request.headSha());

            // Signal that work is available
            workAvailable.signalAll();

            return findById(jobId).orElseThrow();
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public List<StageResult> stages(JobId id) {
        return jdbc.sql("""
                        SELECT stage, status, payload_json, error, duration_ms
                        FROM stage_result
                        WHERE job_id = ?
                        ORDER BY rowid
                        """)
                .param(id.value())
                .query((rs, row) -> {
                    long millis = rs.getLong("duration_ms");
                    Optional<java.time.Duration> duration =
                            rs.wasNull() ? Optional.empty() : Optional.of(java.time.Duration.ofMillis(millis));
                    return new StageResult(
                            id,
                            rs.getString("stage"),
                            rs.getString("status"),
                            Optional.ofNullable(rs.getString("payload_json")),
                            Optional.ofNullable(rs.getString("error")),
                            duration);
                })
                .list();
    }

    @Override
    public Optional<Job> findById(JobId id) {
        return jdbc.sql("SELECT * FROM job WHERE id = ?")
                .param(id.value())
                .query(this::mapJob)
                .optional();
    }

    @Override
    public List<Job> list(JobFilter filter) {
        StringBuilder sql = new StringBuilder("SELECT * FROM job WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (filter.prNumber().isPresent()) {
            sql.append(" AND pr_number = ?");
            params.add(filter.prNumber().getAsInt());
        }

        if (filter.status().isPresent()) {
            sql.append(" AND status = ?");
            params.add(filter.status().get().name());
        }

        sql.append(" ORDER BY priority, created_at");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        for (Object param : params) {
            spec = spec.param(param);
        }

        return spec.query(this::mapJob).list();
    }

    @Override
    public boolean cancel(JobId id) {
        queueLock.lock();
        try {
            Optional<Job> job = findById(id);
            if (job.isEmpty() || job.get().status().isTerminal()) {
                return false;
            }

            if (job.get().status() == JobStatus.RUNNING) {
                // Signal cancellation to running handler
                JobContextImpl context = runningContexts.get(id);
                if (context != null) {
                    context.cancel();
                }
            }

            jdbc.sql("UPDATE job SET status = ?, finished_at = ? WHERE id = ?")
                    .param(JobStatus.CANCELLED.name())
                    .param(clock.instant().toString())
                    .param(id.value())
                    .update();

            events.emit(id, "cancelled", "Job cancelled");
            log.info("Cancelled job {}", id);
            return true;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public boolean resume(JobId id) {
        queueLock.lock();
        try {
            Optional<Job> job = findById(id);
            if (job.isEmpty() || job.get().status() != JobStatus.BUDGET_EXCEEDED) {
                return false;
            }

            // Check if budget now permits
            BigDecimal remaining = costLedger.remainingBudget(
                    job.get().prNumber(), job.get().headSha().orElse(""), BigDecimal.TEN);
            if (remaining.compareTo(BigDecimal.ONE) < 0) {
                return false;
            }

            jdbc.sql("UPDATE job SET status = ? WHERE id = ?")
                    .param(JobStatus.QUEUED.name())
                    .param(id.value())
                    .update();

            events.emit(id, "resumed", "Job resumed");
            log.info("Resumed job {}", id);

            // Signal that work is available
            workAvailable.signalAll();

            return true;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        running = false;

        log.info("Shutting down job queue");

        // Mark running jobs as interrupted
        runningContexts.keySet().forEach(jobId -> {
            jdbc.sql("UPDATE job SET status = ?, finished_at = ? WHERE id = ? AND status = 'RUNNING'")
                    .param(JobStatus.INTERRUPTED.name())
                    .param(clock.instant().toString())
                    .param(jobId.value())
                    .update();
        });

        // Shutdown executors
        if (deterministicExecutor != null) {
            deterministicExecutor.shutdown();
        }
        if (aiExecutor != null) {
            aiExecutor.shutdown();
        }

        try {
            if (deterministicExecutor != null) {
                deterministicExecutor.awaitTermination(10, TimeUnit.SECONDS);
            }
            if (aiExecutor != null) {
                aiExecutor.awaitTermination(10, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void recover() {
        log.info("Starting job recovery");

        // Find all RUNNING and INTERRUPTED jobs
        List<Job> interruptedJobs = jdbc.sql("SELECT * FROM job WHERE status IN ('RUNNING', 'INTERRUPTED')")
                .query(this::mapJob)
                .list();

        for (Job job : interruptedJobs) {
            JobHandler handler = handlers.get(job.type());
            if (handler == null) {
                log.warn("No handler for job {} type {}, marking as ABORTED", job.id(), job.type());
                jdbc.sql("UPDATE job SET status = ?, finished_at = ?, error = ? WHERE id = ?")
                        .param(JobStatus.ABORTED.name())
                        .param(clock.instant().toString())
                        .param("No handler registered")
                        .param(job.id().value())
                        .update();
                continue;
            }

            // Mark as INTERRUPTED if still RUNNING
            if (job.status() == JobStatus.RUNNING) {
                jdbc.sql("UPDATE job SET status = ?, finished_at = ? WHERE id = ?")
                        .param(JobStatus.INTERRUPTED.name())
                        .param(clock.instant().toString())
                        .param(job.id().value())
                        .update();

                events.emit(job.id(), "interrupted", "Job interrupted by restart");
            }

            // Re-queue deterministic jobs
            if (handler.isDeterministic()) {
                jdbc.sql("UPDATE job SET status = ?, started_at = NULL, finished_at = NULL WHERE id = ?")
                        .param(JobStatus.QUEUED.name())
                        .param(job.id().value())
                        .update();

                events.emit(job.id(), "requeued", "Deterministic job requeued after restart");
                log.info("Re-queued deterministic job {} after restart", job.id());
            } else {
                log.info("AI job {} marked as INTERRUPTED, not requeued", job.id());
            }
        }

        log.info("Recovery complete, processed {} interrupted jobs", interruptedJobs.size());
    }

    private void pollLoop() {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                Optional<Job> next = fetchNextJob();
                if (next.isPresent()) {
                    executeJob(next.get());
                } else {
                    // Wait for work to become available
                    queueLock.lock();
                    try {
                        workAvailable.await(1, TimeUnit.SECONDS);
                    } finally {
                        queueLock.unlock();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.error("Error in poll loop", e);
            }
        }
    }

    private Optional<Job> fetchNextJob() {
        queueLock.lock();
        try {
            // Determine which types this executor can handle
            boolean isAiExecutor = Thread.currentThread().getName().contains("ai");

            String typeFilter = isAiExecutor
                    ? "type IN ('REVIEW', 'VERIFY', 'ASK')" // AI types
                    : "type IN ('SYNC', 'ANALYSE', 'EXPORT', 'OVERLAY_APPLY', 'INDEX')"; // Deterministic types

            Optional<Job> job =
                    jdbc.sql("""
                            SELECT * FROM job
                            WHERE status = 'QUEUED' AND %s
                            ORDER BY priority, created_at
                            LIMIT 1
                            """.formatted(typeFilter)).query(this::mapJob).optional();

            if (job.isEmpty()) {
                return Optional.empty();
            }

            Job j = job.get();

            // Check per-PR writer lock
            if (j.type().writesReviewFile() && j.prNumber().isPresent()) {
                Lock prLock = prLocks.computeIfAbsent(j.prNumber().getAsInt(), k -> new ReentrantLock());
                if (!prLock.tryLock()) {
                    // Another job for this PR is running
                    return Optional.empty();
                }
                // We hold the lock now, will release after job completes
            }

            // Check budget for AI jobs
            if (j.type().isAi() && j.prNumber().isPresent()) {
                BigDecimal remaining =
                        costLedger.remainingBudget(j.prNumber(), j.headSha().orElse(""), BigDecimal.TEN);
                if (remaining.compareTo(BigDecimal.ONE) < 0) {
                    jdbc.sql("UPDATE job SET status = ?, finished_at = ?, error = ? WHERE id = ?")
                            .param(JobStatus.BUDGET_EXCEEDED.name())
                            .param(clock.instant().toString())
                            .param("Budget exceeded for PR")
                            .param(j.id().value())
                            .update();
                    events.emit(j.id(), "budget-exceeded", "Budget exceeded for PR");
                    return Optional.empty();
                }
            }

            // Mark as RUNNING
            jdbc.sql("UPDATE job SET status = ?, started_at = ? WHERE id = ?")
                    .param(JobStatus.RUNNING.name())
                    .param(clock.instant().toString())
                    .param(j.id().value())
                    .update();

            events.emit(j.id(), "started", "Job started");
            return Optional.of(j);
        } finally {
            queueLock.unlock();
        }
    }

    private void executeJob(Job job) {
        JobEventsImpl.setMdc(job.id());
        try {
            JobHandler handler = handlers.get(job.type());
            if (handler == null) {
                fail(job.id(), "No handler registered for type " + job.type(), JobStatus.ABORTED);
                return;
            }

            BigDecimal budget = job.type().isAi() && job.prNumber().isPresent()
                    ? costLedger.remainingBudget(job.prNumber(), job.headSha().orElse(""), BigDecimal.TEN)
                    : BigDecimal.ZERO;

            JobContextImpl context = new JobContextImpl(
                    job.id(), dataSource, clock, job.type().isAi() ? Optional.of(budget) : Optional.empty());
            runningContexts.put(job.id(), context);

            try {
                handler.handle(job.id(), job.params(), context);
                succeed(job.id());
            } catch (Exception e) {
                log.error("Job {} failed", job.id(), e);
                String error =
                        e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                fail(job.id(), error, JobStatus.FAILED);
            } finally {
                runningContexts.remove(job.id());
            }
        } finally {
            // Release PR lock if held
            if (job.type().writesReviewFile() && job.prNumber().isPresent()) {
                Lock prLock = prLocks.get(job.prNumber().getAsInt());
                if (prLock != null) {
                    prLock.unlock();
                }
            }
            JobEventsImpl.clearMdc();
        }
    }

    private void succeed(JobId jobId) {
        // A job cancelled while its handler ran stays CANCELLED
        int updated = jdbc.sql("UPDATE job SET status = ?, finished_at = ? WHERE id = ? AND status = 'RUNNING'")
                .param(JobStatus.SUCCEEDED.name())
                .param(clock.instant().toString())
                .param(jobId.value())
                .update();

        if (updated > 0) {
            events.emit(jobId, "succeeded", "Job completed successfully");
            log.info("Job {} succeeded", jobId);
        }

        // Record cost in ledger if present
        Optional<Job> job = findById(jobId);
        if (job.isPresent()
                && job.get().cost().isPresent()
                && job.get().prNumber().isPresent()) {
            jdbc.sql("""
                            INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """)
                    .param(job.get().prNumber().getAsInt())
                    .param(job.get().headSha().orElse(""))
                    .param(jobId.value())
                    .param(job.get().type().name())
                    .param(job.get().cost().get())
                    .param(clock.instant().toString())
                    .update();
        }

        // Signal that work may be available (lock released)
        queueLock.lock();
        try {
            workAvailable.signalAll();
        } finally {
            queueLock.unlock();
        }
    }

    private void fail(JobId jobId, String error, JobStatus status) {
        // A job cancelled while its handler ran stays CANCELLED
        int updated = jdbc.sql(
                        "UPDATE job SET status = ?, finished_at = ?, error = ? WHERE id = ? AND status = 'RUNNING'")
                .param(status.name())
                .param(clock.instant().toString())
                .param(error)
                .param(jobId.value())
                .update();

        if (updated > 0) {
            events.emit(jobId, "failed", "Job failed: " + error);
            log.error("Job {} failed with status {}: {}", jobId, status, error);
        }

        // Signal that work may be available (lock released)
        queueLock.lock();
        try {
            workAvailable.signalAll();
        } finally {
            queueLock.unlock();
        }
    }

    private Job mapJob(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new Job(
                JobId.of(rs.getString("id")),
                JobType.valueOf(rs.getString("type")),
                rs.getObject("pr_number") != null ? OptionalInt.of(rs.getInt("pr_number")) : OptionalInt.empty(),
                Optional.ofNullable(rs.getString("head_sha")),
                rs.getString("params_json"),
                rs.getString("params_hash"),
                JobStatus.valueOf(rs.getString("status")),
                JobPriority.fromValue(rs.getInt("priority")),
                rs.getInt("attempt"),
                Optional.ofNullable(rs.getString("session_id")),
                Optional.ofNullable(rs.getString("model")),
                Optional.ofNullable(rs.getString("effort")),
                Optional.ofNullable(rs.getString("cli_version")),
                Optional.ofNullable(rs.getString("skill_hash")),
                rs.getObject("cost_usd") != null ? Optional.of(rs.getBigDecimal("cost_usd")) : Optional.empty(),
                rs.getObject("tokens_in") != null ? OptionalInt.of(rs.getInt("tokens_in")) : OptionalInt.empty(),
                rs.getObject("tokens_out") != null ? OptionalInt.of(rs.getInt("tokens_out")) : OptionalInt.empty(),
                rs.getObject("turns") != null ? OptionalInt.of(rs.getInt("turns")) : OptionalInt.empty(),
                Instant.parse(rs.getString("created_at")),
                rs.getString("started_at") != null
                        ? Optional.of(Instant.parse(rs.getString("started_at")))
                        : Optional.empty(),
                rs.getString("finished_at") != null
                        ? Optional.of(Instant.parse(rs.getString("finished_at")))
                        : Optional.empty(),
                Optional.ofNullable(rs.getString("error")));
    }

    private static String hashParams(String params) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(params.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }
}
