package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobRefusedException;
import dev.joao.skeptic.jobs.StageResult;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Job queue implementation with deduplication, priorities, three executors, per-PR writer lock, recovery and cost
 * caps (DESIGN §5). The executors are lanes: two deterministic workers, one AI worker for every AI job but
 * {@code ASK}, and one worker for {@code ASK} alone (finding-threads §2.1), so a reply never waits for a review and two
 * replies never run at once.
 *
 * <p>Every status change is one conditional update together with its event, in one transaction: a job that ended
 * keeps its status whatever arrives later, and a reader that sees a terminal status also sees the event that
 * recorded it. {@code queueLock} is always taken before the database connection, never inside a transaction.
 */
public final class JobQueueImpl implements JobQueue {
    private static final int DETERMINISTIC_WORKERS = 2;

    /** How long {@link #close()} waits for each executor's cancelled handlers to return before interrupting them. */
    public static final Duration DEFAULT_CLOSE_GRACE = Duration.ofSeconds(10);

    /** How long {@link #close()} waits after interrupting the handlers. */
    private static final Duration AFTER_INTERRUPT = Duration.ofSeconds(5);

    private static final BigDecimal MIN_AI_BUDGET = BigDecimal.ONE;
    private static final BigDecimal MAX_PER_CALL = BigDecimal.TEN;
    private static final Set<JobStatus> LIVE = Set.of(JobStatus.QUEUED, JobStatus.RUNNING);
    private static final Set<JobStatus> RUNNING_ONLY = Set.of(JobStatus.RUNNING);
    private static final Set<JobStatus> RUNNING_OR_INTERRUPTED = Set.of(JobStatus.RUNNING, JobStatus.INTERRUPTED);

    /**
     * Background work (wave M3 review, WF4-1): claimed only when no other job of its kind waits, whatever the
     * priorities, and one at a time, so a waiting job of it never holds a worker. The index runs a child JVM of up to
     * 4 GB for minutes.
     */
    private static final Set<JobType> BACKGROUND = Set.of(JobType.INDEX);

    /**
     * The lane of the {@code ASK} worker. An ask is never resumed (each reply is a fresh session), and its own
     * handler decides its budget: it may run on what remains under the cap, however little, and says so in the thread
     * when nothing does. An {@code EXPLAIN} (AI-9) shares the lane on the same terms: read-only, never resumed, its
     * budget its handler's.
     */
    private static final Set<JobType> ASK_LANE = Set.of(JobType.ASK, JobType.EXPLAIN);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The executors' lanes. */
    private enum Lane {
        DETERMINISTIC,
        AI,
        ASK;

        boolean claims(JobType type) {
            return switch (this) {
                case DETERMINISTIC -> !type.isAi();
                case AI -> type.isAi() && !ASK_LANE.contains(type);
                case ASK -> ASK_LANE.contains(type);
            };
        }
    }

    /** How many times one job resumes by itself after the Mac's down time stopped it, before it waits for a click. */
    public static final int MAX_AUTO_RESUMES = 3;

    private static final Logger log = LoggerFactory.getLogger(JobQueueImpl.class);

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final UlidGenerator ulidGenerator;
    private final JobEvents events;
    private final CostLedger costLedger;
    private final Duration closeGrace;
    private final Downtime downtime;

    /**
     * AI jobs the user started that the Mac's down time stopped in this session (JOB-2): they resume by themselves once
     * the Mac is available again. A job stopped in an earlier session waits for a click.
     */
    private final Set<JobId> resumeAfterWake = ConcurrentHashMap.newKeySet();

    /** How many times each job resumed by itself. */
    private final Map<JobId, Integer> autoResumes = new ConcurrentHashMap<>();

    private final Map<JobType, JobHandler> handlers = new HashMap<>();
    /** Contexts of jobs whose handler is running or about to run, cancelled ones included. */
    private final Map<JobId, JobContextImpl> runningContexts = new ConcurrentHashMap<>();
    /** PRs whose writer lock is held. Guarded by {@code queueLock}. */
    private final Set<Integer> lockedPrs = new HashSet<>();

    private final Lock queueLock = new ReentrantLock();
    private final Condition workAvailable = queueLock.newCondition();

    private final ExecutorService deterministicExecutor;
    private final ExecutorService aiExecutor;
    private final ExecutorService askExecutor;
    private volatile boolean running = false;
    private volatile boolean closed = false;

    public JobQueueImpl(
            DataSource dataSource, Clock clock, UlidGenerator ulidGenerator, JobEvents events, CostLedger costLedger) {
        this(dataSource, clock, ulidGenerator, events, costLedger, DEFAULT_CLOSE_GRACE);
    }

    public JobQueueImpl(
            DataSource dataSource,
            Clock clock,
            UlidGenerator ulidGenerator,
            JobEvents events,
            CostLedger costLedger,
            Duration closeGrace) {
        this(dataSource, clock, ulidGenerator, events, costLedger, closeGrace, Downtime.none());
    }

    /**
     * A queue that measures each job's run time on {@code downtime}'s monotonic source, counts the Mac's sleep within
     * it, and resumes the user's AI jobs its down time stopped once the Mac is available (JOB-2).
     */
    public JobQueueImpl(
            DataSource dataSource,
            Clock clock,
            UlidGenerator ulidGenerator,
            JobEvents events,
            CostLedger costLedger,
            Duration closeGrace,
            Downtime downtime) {
        this.downtime = downtime;
        this.dataSource = dataSource;
        this.jdbc = JdbcClient.create(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.clock = clock;
        this.ulidGenerator = ulidGenerator;
        this.events = events;
        this.costLedger = costLedger;
        this.closeGrace = closeGrace;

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
        this.askExecutor = Executors.newFixedThreadPool(1, r -> {
            Thread t = new Thread(r, "job-ask");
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
        if (running || closed) {
            return;
        }
        running = true;
        recover();
        // One poll loop per worker: DESIGN §5.3 runs two deterministic jobs at once
        for (int i = 0; i < DETERMINISTIC_WORKERS; i++) {
            @SuppressWarnings("unused")
            var deterministicFuture = deterministicExecutor.submit(() -> pollLoop(Lane.DETERMINISTIC));
        }
        @SuppressWarnings("unused")
        var aiFuture = aiExecutor.submit(() -> pollLoop(Lane.AI));
        @SuppressWarnings("unused")
        var askFuture = askExecutor.submit(() -> pollLoop(Lane.ASK));
    }

    @Override
    public Enqueued submit(EnqueueRequest request) {
        return submit(request, job -> {});
    }

    @Override
    public Enqueued submit(EnqueueRequest request, Consumer<JobId> bind) {
        queueLock.lock();
        try {
            String paramsHash = hashParams(request.params());
            Integer pr = request.prNumber().isPresent() ? request.prNumber().getAsInt() : null;

            // Only queued and running jobs deduplicate. A new job identical to a cancelled one whose handler still
            // runs is created, and claimNext holds it back until that handler returns (DESIGN §5.3)
            Optional<Job> existing = jdbc
                    .sql("""
                            SELECT * FROM job
                            WHERE type = ? AND pr_number IS ? AND head_sha = ? AND params_hash = ?
                                AND status IN ('QUEUED', 'RUNNING')
                            ORDER BY created_at DESC, id DESC
                            """)
                    .param(request.type().name())
                    .param(pr)
                    .param(request.headSha())
                    .param(paramsHash)
                    .query(this::mapJob)
                    .list()
                    .stream()
                    .findFirst();
            if (existing.isPresent()) {
                log.info(
                        "Job {} already exists for type={}, pr={}, head={}, returning existing",
                        existing.get().id(),
                        request.type(),
                        request.prNumber(),
                        request.headSha());
                return new Enqueued(existing.get(), false);
            }
            if (request.type() == JobType.ASK && request.prNumber().isPresent()) {
                refuseOverAskLimits(request, request.prNumber().getAsInt());
            }
            if (request.type() == JobType.EXPLAIN && request.prNumber().isPresent()) {
                refuseSecondExplain(request.prNumber().getAsInt());
            }

            JobId jobId = JobId.of(ulidGenerator.next());
            Instant now = clock.instant();
            transactions.executeWithoutResult(status -> {
                jdbc.sql("""
                                INSERT INTO job (
                                    id, type, pr_number, head_sha, params_json, params_hash,
                                    status, priority, created_at
                                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """)
                        .param(jobId.value())
                        .param(request.type().name())
                        .param(pr)
                        .param(request.headSha())
                        .param(request.params())
                        .param(paramsHash)
                        .param(JobStatus.QUEUED.name())
                        .param(request.priority().value())
                        .param(now.toString())
                        .update();
                events.emit(jobId, "queued", "Job queued");
                // In the insert's transaction and under the queue lock: no worker sees the job before this
                bind.accept(jobId);
            });
            log.info(
                    "Enqueued job {} type={} pr={} head={}",
                    jobId,
                    request.type(),
                    request.prNumber(),
                    request.headSha());
            workAvailable.signalAll();
            return new Enqueued(findById(jobId).orElseThrow(), true);
        } finally {
            queueLock.unlock();
        }
    }

    /**
     * At most one {@code ASK} queued or running per finding and {@link #MAX_ASKS_PER_PR} per PR (finding-threads §1).
     * Called holding {@code queueLock}, so two submits can't both pass.
     */
    private void refuseOverAskLimits(EnqueueRequest request, int pr) {
        List<String> live = jdbc.sql("""
                        SELECT params_json FROM job
                        WHERE type = ? AND pr_number = ? AND status IN ('QUEUED', 'RUNNING')
                        """)
                .param(request.type().name())
                .param(pr)
                .query(String.class)
                .list();
        Optional<String> finding = askFinding(request.params());
        if (finding.isPresent() && live.stream().map(JobQueueImpl::askFinding).anyMatch(finding::equals)) {
            throw new JobRefusedException(
                    ASK_RUNNING, "the agent is already answering on finding " + finding.get() + ": wait for its reply");
        }
        if (live.size() >= MAX_ASKS_PER_PR) {
            throw new JobRefusedException(
                    ASK_QUEUE_FULL,
                    "PR " + pr + " already has " + live.size() + " replies queued or running, the most it may have");
        }
    }

    /**
     * At most one {@code EXPLAIN} queued or running per PR (AI-9). Called holding {@code queueLock}, so two submits
     * can't both pass.
     */
    private void refuseSecondExplain(int pr) {
        Optional<String> live = jdbc.sql("""
                        SELECT id FROM job
                        WHERE type = ? AND pr_number = ? AND status IN ('QUEUED', 'RUNNING')
                        ORDER BY created_at, id LIMIT 1
                        """)
                .param(JobType.EXPLAIN.name())
                .param(pr)
                .query(String.class)
                .optional();
        if (live.isPresent()) {
            throw new JobRefusedException(
                    EXPLAIN_RUNNING,
                    "PR " + pr + " already has an explanation queued or running (job " + live.get() + "): wait for it");
        }
    }

    /** The {@code finding} of an {@code ASK}'s params, empty when the params name none. */
    static Optional<String> askFinding(String params) {
        try {
            JsonNode finding = JSON.readTree(params).path("finding");
            return finding.isString() ? Optional.of(finding.asString()) : Optional.empty();
        } catch (JacksonException e) {
            return Optional.empty();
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
                    Optional<Duration> duration =
                            rs.wasNull() ? Optional.empty() : Optional.of(Duration.ofMillis(millis));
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
                .optional()
                .map(this::withLiveRunTime);
    }

    /**
     * A running job's run time and sleep so far: what earlier attempts recorded plus this attempt's. Read after the
     * query, never inside it, since the clocks' check may record a sleep.
     */
    private Job withLiveRunTime(Job read) {
        JobContextImpl context = runningContexts.get(read.id());
        if (context == null || context.isRunTimeRecorded()) {
            return read;
        }
        // The ending may have written this attempt's run time since the row was read, with the context still
        // registered: read the row again under the lock the ending holds, so the attempt counts once (FIX-32)
        context.runTimeLock().lock();
        try {
            Job job = jdbc.sql("SELECT * FROM job WHERE id = ?")
                    .param(read.id().value())
                    .query(this::mapJob)
                    .optional()
                    .orElse(read);
            if (context.isRunTimeRecorded()) {
                return job;
            }
            return withAttempt(job, runTimeOf(context));
        } finally {
            context.runTimeLock().unlock();
        }
    }

    private static Job withAttempt(Job job, RunTime attempt) {
        return new Job(
                job.id(),
                job.type(),
                job.prNumber(),
                job.headSha(),
                job.params(),
                job.paramsHash(),
                job.status(),
                job.priority(),
                job.attempt(),
                job.sessionId(),
                job.model(),
                job.effort(),
                job.cliVersion(),
                job.skillHash(),
                job.cost(),
                job.tokensIn(),
                job.tokensOut(),
                job.turns(),
                job.created(),
                job.started(),
                job.finished(),
                job.error(),
                OptionalLong.of(job.runMs().orElse(0) + attempt.runMs()),
                OptionalLong.of(job.sleptMs().orElse(0) + attempt.sleptMs()));
    }

    /** One attempt's run time and the Mac's sleep within it, in milliseconds. */
    private record RunTime(long runMs, long sleptMs) {}

    private RunTime runTimeOf(JobContextImpl context) {
        Duration slept = downtime.sleptSoFar().minus(context.sleptAtStart());
        long run = downtime.nanos() - context.startNanos();
        return new RunTime(Math.max(0, run / 1_000_000), Math.max(0, slept.toMillis()));
    }

    @Override
    public List<Job> list(JobFilter filter) {
        return query(filter, " ORDER BY priority, created_at", OptionalInt.empty());
    }

    @Override
    public List<Job> latest(JobFilter filter, int limit) {
        if (limit < 1) {
            return List.of();
        }
        return query(filter, " ORDER BY created_at DESC, id DESC", OptionalInt.of(limit));
    }

    private List<Job> query(JobFilter filter, String order, OptionalInt limit) {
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
        sql.append(order);
        if (limit.isPresent()) {
            sql.append(" LIMIT ?");
            params.add(limit.getAsInt());
        }
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        for (Object param : params) {
            spec = spec.param(param);
        }
        return spec.query(this::mapJob).list().stream()
                .map(this::withLiveRunTime)
                .toList();
    }

    @Override
    public boolean cancel(JobId id) {
        boolean neverRan;
        queueLock.lock();
        try {
            if (!transition(id, LIVE, JobStatus.CANCELLED, Optional.empty(), "Job cancelled")) {
                return false;
            }
            // A claim marks the job RUNNING and registers its context under this lock, so no context means queued
            JobContextImpl context = runningContexts.get(id);
            if (context != null) {
                context.cancel();
            }
            neverRan = context == null;
            log.info("Cancelled job {}", id);
        } finally {
            queueLock.unlock();
        }
        if (neverRan) {
            abandoned(id);
        }
        return true;
    }

    /** Tells the job's handler it ended without running, outside the lock: the cleanup may take a while. */
    private void abandoned(JobId id) {
        Optional<JobHandler> handler = findById(id).map(job -> handlers.get(job.type()));
        if (handler.isEmpty()) {
            return;
        }
        try {
            handler.get().abandoned(id);
        } catch (RuntimeException e) {
            log.warn("Cleanup of abandoned job {} failed", id, e);
        }
    }

    @Override
    public boolean resume(JobId id) {
        return resume(id, "Job resumed");
    }

    private boolean resume(JobId id, String summary) {
        queueLock.lock();
        try {
            Optional<Job> job = findById(id);
            if (job.isEmpty() || !resumable(job.get()) || runningContexts.containsKey(id)) {
                return false;
            }
            JobStatus from = job.get().status();
            if (remainingForPr(job.get()).compareTo(MIN_AI_BUDGET) < 0) {
                return false;
            }
            Boolean resumed = transactions.execute(status -> {
                int updated = jdbc.sql("""
                                UPDATE job
                                SET status = 'QUEUED', attempt = attempt + 1, started_at = NULL, finished_at = NULL,
                                    error = NULL
                                WHERE id = ? AND status = ?
                                """).param(id.value()).param(from.name()).update();
                if (updated == 0) {
                    return false;
                }
                events.emit(id, "resumed", summary);
                return true;
            });
            if (!Boolean.TRUE.equals(resumed)) {
                return false;
            }
            log.info("Resumed job {}", id);
            workAvailable.signalAll();
            return true;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public boolean dismiss(JobId id, String reason) {
        queueLock.lock();
        try {
            Optional<Job> job = findById(id);
            if (job.isEmpty()
                    || (job.get().status() != JobStatus.BUDGET_EXCEEDED
                            && job.get().status() != JobStatus.INTERRUPTED)
                    || runningContexts.containsKey(id)) {
                return false;
            }
            if (!replaceEnded(
                    id,
                    job.get().status(),
                    JobStatus.CANCELLED,
                    DISMISSED + ": " + reason,
                    "dismissed",
                    "Job dismissed, it can no longer be resumed: " + reason)) {
                return false;
            }
            log.info("Dismissed job {}", id);
        } finally {
            queueLock.unlock();
        }
        abandoned(id);
        return true;
    }

    @Override
    public boolean settle(JobId id, JobStatus to, String reason) {
        if (!to.isTerminal()) {
            return false;
        }
        queueLock.lock();
        try {
            Optional<Job> job = findById(id);
            // Before start() a RUNNING row is one a previous process left: the start-up settles exactly that row, so
            // recover() must not make it INTERRUPTED afterwards (wave M3 review, F16-2)
            boolean leftRunning = job.isPresent() && job.get().status() == JobStatus.RUNNING && !running && !closed;
            if (job.isEmpty() || !(job.get().status().isTerminal() || leftRunning) || runningContexts.containsKey(id)) {
                return false;
            }
            JobStatus from = job.get().status();
            boolean settled = replaceEnded(
                    id,
                    from,
                    to,
                    reason,
                    "settled",
                    "Job settled from " + JobOutcome.eventType(from) + " to " + JobOutcome.eventType(to) + ": "
                            + reason);
            if (settled) {
                log.info("Settled job {} from {} to {}", id, from, to);
            }
            return settled;
        } finally {
            queueLock.unlock();
        }
    }

    /**
     * Replaces the ended status {@code from} with {@code to}, keeping when it ended (now for a row a crash left
     * running, which never ended), and stores the event.
     */
    private boolean replaceEnded(
            JobId id, JobStatus from, JobStatus to, String error, String eventType, String summary) {
        Boolean changed = transactions.execute(status -> {
            int updated = jdbc.sql("""
                            UPDATE job SET status = ?, error = ?, finished_at = COALESCE(finished_at, ?)
                            WHERE id = ? AND status = ?
                            """)
                    .param(to.name())
                    .param(error)
                    .param(clock.instant().toString())
                    .param(id.value())
                    .param(from.name())
                    .update();
            if (updated == 0) {
                return false;
            }
            events.emit(id, eventType, summary);
            return true;
        });
        return Boolean.TRUE.equals(changed);
    }

    /**
     * A budget-exceeded job, or an AI job interrupted by a shutdown: its session can be resumed (DESIGN §5.5). Never an
     * {@code ASK}, whose every reply is a fresh session (finding-threads §2.2).
     */
    private static boolean resumable(Job job) {
        if (ASK_LANE.contains(job.type())) {
            return false;
        }
        return job.status() == JobStatus.BUDGET_EXCEEDED
                || (job.status() == JobStatus.INTERRUPTED && job.type().isAi());
    }

    /**
     * Resumes the AI jobs the user started that the Mac's sleep or a network loss stopped in this session, once the
     * Mac is available again: awake for {@link Downtime#MIN_AWAKE}, the network not known down (JOB-2). Each job at
     * most {@link #MAX_AUTO_RESUMES} times. The AI worker calls it whenever it is idle.
     *
     * @return how many jobs it resumed
     */
    public int resumeAfterWake() {
        if (resumeAfterWake.isEmpty() || !downtime.isAvailable()) {
            return 0;
        }
        int resumed = 0;
        for (JobId id : List.copyOf(resumeAfterWake)) {
            Optional<Job> job = findById(id);
            boolean stillStopped = job.isPresent()
                    && job.get().status() == JobStatus.INTERRUPTED
                    && job.get().error().filter(JobOutcome::byDowntime).isPresent();
            if (!stillStopped) {
                // Resumed or dismissed by the user meanwhile
                resumeAfterWake.remove(id);
                continue;
            }
            if (resume(id, "Job resumed by itself: the Mac is awake and the network counts as back")) {
                autoResumes.merge(id, 1, Integer::sum);
                resumed++;
                resumeAfterWake.remove(id);
                log.info("Resumed job {} after the Mac's down time", id);
            } else if (!runningContexts.containsKey(id)) {
                // Refused for good, such as no budget left: the user decides
                resumeAfterWake.remove(id);
            }
        }
        return resumed;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        running = false;
        log.info("Shutting down job queue");

        queueLock.lock();
        try {
            // INTERRUPTED first, so a handler that returns once cancelled doesn't end its job as SUCCEEDED
            for (JobId id : List.copyOf(runningContexts.keySet())) {
                transition(
                        id,
                        RUNNING_ONLY,
                        JobStatus.INTERRUPTED,
                        Optional.of("Skeptic stopped while the job ran"),
                        "Job interrupted: Skeptic stopped");
            }
            runningContexts.values().forEach(JobContextImpl::shutDown);
            workAvailable.signalAll();
        } finally {
            queueLock.unlock();
        }

        List<ExecutorService> executors = List.of(deterministicExecutor, aiExecutor, askExecutor);
        executors.forEach(ExecutorService::shutdown);
        try {
            boolean stopped = true;
            for (ExecutorService executor : executors) {
                stopped &= executor.awaitTermination(closeGrace.toMillis(), TimeUnit.MILLISECONDS);
            }
            if (!stopped) {
                log.warn("Job handlers still running after {}, interrupting them", closeGrace);
                executors.forEach(ExecutorService::shutdownNow);
                stopped = true;
                for (ExecutorService executor : executors) {
                    stopped &= executor.awaitTermination(AFTER_INTERRUPT.toMillis(), TimeUnit.MILLISECONDS);
                }
                if (!stopped) {
                    log.error("Job handlers {} did not stop", runningContexts.keySet());
                }
            }
        } catch (InterruptedException e) {
            executors.forEach(ExecutorService::shutdownNow);
            Thread.currentThread().interrupt();
        }
    }

    private void recover() {
        log.info("Starting job recovery");
        List<Job> interruptedJobs = jdbc.sql("SELECT * FROM job WHERE status IN ('RUNNING', 'INTERRUPTED')")
                .query(this::mapJob)
                .list();

        for (Job job : interruptedJobs) {
            JobHandler handler = handlers.get(job.type());
            if (handler == null && job.type().isAi()) {
                // An AI job is never re-run automatically, so it waits INTERRUPTED for a resume whether or not its
                // handler is registered on this start (claude missing from PATH, say)
                if (job.status() == JobStatus.RUNNING) {
                    transition(
                            job.id(),
                            RUNNING_ONLY,
                            JobStatus.INTERRUPTED,
                            Optional.empty(),
                            "Job interrupted by restart");
                }
                log.warn("No handler for AI job {} type {}, left INTERRUPTED", job.id(), job.type());
                continue;
            }
            if (handler == null) {
                log.warn("No handler for job {} type {}, marking as ABORTED", job.id(), job.type());
                transition(
                        job.id(),
                        Set.of(JobStatus.RUNNING, JobStatus.INTERRUPTED),
                        JobStatus.ABORTED,
                        Optional.of("No handler registered"),
                        "Job aborted: no handler for " + job.type());
                continue;
            }

            if (job.status() == JobStatus.RUNNING) {
                transition(
                        job.id(), RUNNING_ONLY, JobStatus.INTERRUPTED, Optional.empty(), "Job interrupted by restart");
            }

            if (handler.isDeterministic()) {
                transactions.executeWithoutResult(status -> {
                    jdbc.sql("UPDATE job SET status = ?, started_at = NULL, finished_at = NULL WHERE id = ?")
                            .param(JobStatus.QUEUED.name())
                            .param(job.id().value())
                            .update();
                    events.emit(job.id(), "requeued", "Deterministic job requeued after restart");
                });
                log.info("Re-queued deterministic job {} after restart", job.id());
            } else {
                log.info("AI job {} marked as INTERRUPTED, not requeued", job.id());
            }
        }
        log.info("Recovery complete, processed {} interrupted jobs", interruptedJobs.size());
    }

    private void pollLoop(Lane lane) {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                Optional<Claimed> next = claimNext(lane);
                if (next.isPresent()) {
                    execute(next.get());
                } else {
                    if (lane == Lane.AI) {
                        resumeAfterWake();
                    }
                    queueLock.lock();
                    try {
                        if (running) {
                            workAvailable.await(1, TimeUnit.SECONDS);
                        }
                    } finally {
                        queueLock.unlock();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException | Error e) {
                // The worker keeps polling: an Error must not leave the executor without a loop (F5-4)
                log.error("Error in poll loop", e);
            }
        }
    }

    /** A job marked RUNNING by a worker, with its context registered and its PR lock held when it needs one. */
    private record Claimed(Job job, JobContextImpl context, OptionalInt lockedPr) {}

    /**
     * The first queued job of the worker's kind that can run now. Jobs whose PR writer lock is held are skipped,
     * not waited for, so they don't hold up jobs behind them. An AI job without budget left ends BUDGET_EXCEEDED, but
     * not an {@code ASK}: its handler spends what remains and answers in the thread when nothing does.
     */
    private Optional<Claimed> claimNext(Lane lane) {
        queueLock.lock();
        try {
            if (!running) {
                return Optional.empty();
            }
            String types = Arrays.stream(JobType.values())
                    .filter(lane::claims)
                    .map(t -> "'" + t.name() + "'")
                    .collect(Collectors.joining(", "));
            String background =
                    BACKGROUND.stream().map(t -> "'" + t.name() + "'").collect(Collectors.joining(", "));
            List<Job> queued = jdbc.sql("""
                            SELECT * FROM job
                            WHERE status = 'QUEUED' AND type IN (%s)
                            ORDER BY CASE WHEN type IN (%s) THEN 1 ELSE 0 END, priority, created_at, id
                            """.formatted(types, background))
                    .query(this::mapJob)
                    .list();
            Set<String> handlersRunning = runningContexts.values().stream()
                    .map(JobContextImpl::dedupKey)
                    .collect(Collectors.toSet());
            Set<String> typesRunning = runningContexts.values().stream()
                    .map(JobContextImpl::typeName)
                    .collect(Collectors.toSet());
            for (Job job : queued) {
                if (handlersRunning.contains(dedupKey(job))) {
                    // An identical job was cancelled and its handler hasn't returned yet: the two must not race
                    continue;
                }
                if (BACKGROUND.contains(job.type())
                        && typesRunning.contains(job.type().name())) {
                    // One at a time, and the worker stays free for the work behind it (WF4-1)
                    continue;
                }
                OptionalInt pr = writerLockFor(job);
                if (pr.isPresent() && lockedPrs.contains(pr.getAsInt())) {
                    continue;
                }
                Optional<BigDecimal> budget = Optional.empty();
                if (job.type().isAi()) {
                    if (!ASK_LANE.contains(job.type())
                            && job.prNumber().isPresent()
                            && remainingForPr(job).compareTo(MIN_AI_BUDGET) < 0) {
                        transition(
                                job.id(),
                                Set.of(JobStatus.QUEUED),
                                JobStatus.BUDGET_EXCEEDED,
                                Optional.of("Budget exceeded for PR"),
                                "Budget exceeded for PR");
                        continue;
                    }
                    budget = Optional.of(budgetFor(job));
                }
                return Optional.of(claim(job, pr, budget));
            }
            return Optional.empty();
        } finally {
            queueLock.unlock();
        }
    }

    /** Takes the PR lock, marks the job RUNNING and registers its context. Called holding {@code queueLock}. */
    private Claimed claim(Job job, OptionalInt pr, Optional<BigDecimal> budget) {
        pr.ifPresent(lockedPrs::add);
        try {
            JobContextImpl context =
                    new JobContextImpl(job, dataSource, clock, budget, downtime.nanos(), downtime.sleptSoFar());
            transactions.executeWithoutResult(status -> {
                jdbc.sql("UPDATE job SET status = 'RUNNING', started_at = ? WHERE id = ? AND status = 'QUEUED'")
                        .param(clock.instant().toString())
                        .param(job.id().value())
                        .update();
                events.emit(job.id(), "started", "Job started");
            });
            runningContexts.put(job.id(), context);
            return new Claimed(job, context, pr);
        } catch (RuntimeException e) {
            pr.ifPresent(lockedPrs::remove);
            throw e;
        }
    }

    private static OptionalInt writerLockFor(Job job) {
        return job.type().writesReviewFile() ? job.prNumber() : OptionalInt.empty();
    }

    private void execute(Claimed claimed) {
        Job job = claimed.job();
        JobEventsImpl.setMdc(job.id());
        try {
            JobHandler handler = handlers.get(job.type());
            JobContextImpl context = claimed.context();
            if (handler == null) {
                end(job, context, JobStatus.ABORTED, Optional.of("No handler registered for type " + job.type()));
                return;
            }
            try {
                if (!context.isCancelled()) {
                    handler.handle(job.id(), job.params(), context);
                }
                end(job, context, JobStatus.SUCCEEDED, Optional.empty(), endsFrom(context));
            } catch (JobOutcomeException e) {
                JobOutcome outcome = e.outcome();
                end(job, context, outcome.status(), Optional.of(outcome.reason()), endsFrom(context));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                end(job, context, JobStatus.INTERRUPTED, Optional.of("interrupted"));
            } catch (Exception e) {
                log.error("Job {} failed", job.id(), e);
                String error =
                        e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                end(job, context, JobStatus.FAILED, Optional.of(error));
            } catch (Error e) {
                // StackOverflowError, NoClassDefFoundError...: the job fails and the worker goes on to the next one
                log.error("Job {} failed with an error", job.id(), e);
                end(job, context, JobStatus.FAILED, Optional.of(e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        } finally {
            recordRunTime(job.id(), claimed.context());
            queueLock.lock();
            try {
                runningContexts.remove(job.id());
                claimed.lockedPr().ifPresent(lockedPrs::remove);
                workAvailable.signalAll();
            } finally {
                queueLock.unlock();
            }
            JobEventsImpl.clearMdc();
        }
    }

    /** Ends a RUNNING job. A job that was cancelled or interrupted meanwhile keeps that status. */
    private void end(Job job, JobContextImpl context, JobStatus status, Optional<String> error) {
        end(job, context, status, error, RUNNING_ONLY);
    }

    /**
     * The statuses a handler's own ending replaces: RUNNING, and INTERRUPTED too once the handler said it reached an
     * outcome of its own (F9-2). A user's CANCELLED is never replaced.
     */
    private static Set<JobStatus> endsFrom(JobContextImpl context) {
        return context.hasReachedOutcome() ? RUNNING_OR_INTERRUPTED : RUNNING_ONLY;
    }

    /**
     * Ends a job that is in one of {@code from}, writing the attempt's run time with the status. A job the Mac's down
     * time stopped is remembered for a resume after the wake when the user started it, and a network loss is recorded
     * as a system event.
     */
    private void end(Job job, JobContextImpl context, JobStatus status, Optional<String> error, Set<JobStatus> from) {
        JobId id = job.id();
        String summary = status == JobStatus.SUCCEEDED
                ? "Job completed successfully"
                : "Job " + JobOutcome.eventType(status) + ": " + error.orElse("");
        if (transition(id, from, status, error, summary, Optional.of(context))) {
            if (status == JobStatus.SUCCEEDED) {
                log.info("Job {} succeeded", id);
            } else {
                log.warn("Job {} ended {}: {}", id, status, error.orElse(""));
            }
            if (status == JobStatus.INTERRUPTED
                    && error.filter(JobOutcome::byDowntime).isPresent()) {
                stoppedByDowntime(job, error.get());
            }
        }
    }

    private void stoppedByDowntime(Job job, String error) {
        if (error.startsWith(JobOutcome.NETWORK_LOST)) {
            downtime.networkLost("job " + job.id().value(), error);
        }
        if (job.type().isAi()
                && !ASK_LANE.contains(job.type())
                && job.priority() == JobPriority.USER
                && autoResumes.getOrDefault(job.id(), 0) < MAX_AUTO_RESUMES) {
            resumeAfterWake.add(job.id());
        }
    }

    /**
     * Writes the attempt's run time when the ending did not: a job cancelled, or marked interrupted by a shutdown,
     * while its handler ran.
     */
    private void recordRunTime(JobId id, JobContextImpl context) {
        context.runTimeLock().lock();
        try {
            if (context.isRunTimeRecorded()) {
                return;
            }
            RunTime attempt = runTimeOf(context);
            if (!context.markRunTimeRecorded()) {
                return;
            }
            jdbc.sql("""
                            UPDATE job SET run_ms = COALESCE(run_ms, 0) + ?, slept_ms = COALESCE(slept_ms, 0) + ?
                            WHERE id = ?
                            """)
                    .param(attempt.runMs())
                    .param(attempt.sleptMs())
                    .param(id.value())
                    .update();
        } catch (RuntimeException e) {
            log.warn("Could not record the run time of job {}", id, e);
        } finally {
            context.runTimeLock().unlock();
        }
    }

    /**
     * Moves the job from one of {@code from} to the terminal status {@code to} and stores the event that records
     * it, in one transaction.
     *
     * @return false, changing nothing, when the job was in none of {@code from}
     */
    private boolean transition(JobId id, Set<JobStatus> from, JobStatus to, Optional<String> error, String summary) {
        return transition(id, from, to, error, summary, Optional.empty());
    }

    /**
     * {@link #transition(JobId, Set, JobStatus, Optional, String)} that also adds the attempt's run time, when the
     * handler's context is given and its run time is not written yet.
     */
    private boolean transition(
            JobId id,
            Set<JobStatus> from,
            JobStatus to,
            Optional<String> error,
            String summary,
            Optional<JobContextImpl> context) {
        String placeholders = from.stream().map(s -> "?").collect(Collectors.joining(", "));
        // The attempt's run time is written with the status and marked recorded in the same commit, under the
        // context's lock, so a read never finds it in the row and still live, which counted it twice (FIX-32). The
        // lock is released first thing after the commit, before the event's listeners run.
        Optional<RunLock> lock = context.filter(c -> !c.isRunTimeRecorded()).map(RunLock::take);
        try {
            Optional<RunTime> attempt =
                    lock.filter(l -> !l.context().isRunTimeRecorded()).map(l -> runTimeOf(l.context()));
            Boolean changed = transactions.execute(status -> {
                JdbcClient.StatementSpec spec = jdbc.sql("UPDATE job SET status = ?, finished_at = ?, error = ?,"
                                + " run_ms = COALESCE(run_ms, 0) + ?, slept_ms = COALESCE(slept_ms, 0) + ?"
                                + " WHERE id = ? AND status IN (" + placeholders + ")")
                        .param(to.name())
                        .param(clock.instant().toString())
                        .param(error.orElse(null))
                        .param(attempt.map(RunTime::runMs).orElse(0L))
                        .param(attempt.map(RunTime::sleptMs).orElse(0L))
                        .param(id.value());
                for (JobStatus s : from) {
                    spec = spec.param(s.name());
                }
                if (spec.update() == 0) {
                    return false;
                }
                if (attempt.isPresent()) {
                    lock.orElseThrow().markWithCommit();
                }
                events.emit(id, JobOutcome.eventType(to), summary);
                return true;
            });
            return Boolean.TRUE.equals(changed);
        } finally {
            lock.ifPresent(RunLock::release);
        }
    }

    /**
     * An attempt's run-time lock held by a transition. Released when the transition returns at the latest, or first
     * thing once the transaction that marks the run time recorded completes, which unmarks it on a rollback.
     */
    private record RunLock(JobContextImpl context, AtomicBoolean held) {
        static RunLock take(JobContextImpl context) {
            context.runTimeLock().lock();
            return new RunLock(context, new AtomicBoolean(true));
        }

        void markWithCommit() {
            context.markRunTimeRecorded();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public int getOrder() {
                    return Ordered.HIGHEST_PRECEDENCE;
                }

                @Override
                public void afterCommit() {
                    release();
                }

                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        context.unmarkRunTimeRecorded();
                    }
                    release();
                }
            });
        }

        void release() {
            if (held.getAndSet(false)) {
                context.runTimeLock().unlock();
            }
        }
    }

    /** What remains under the PR head's cap after every job's spend, this one's included. */
    private BigDecimal remainingForPr(Job job) {
        return costLedger.remainingBudget(job.prNumber(), job.headSha().orElse(""), MAX_PER_CALL);
    }

    /**
     * The budget the job's context reports: the cap less what other jobs spent on the PR head. The handler
     * subtracts its own spend, which for a resumed job includes earlier attempts.
     */
    private BigDecimal budgetFor(Job job) {
        if (job.prNumber().isEmpty()) {
            return costLedger.remainingBudget(OptionalInt.empty(), job.headSha().orElse(""), MAX_PER_CALL);
        }
        int pr = job.prNumber().getAsInt();
        BigDecimal others = jdbc.sql("""
                        SELECT COALESCE(SUM(cost_usd), 0) FROM cost_ledger
                        WHERE pr_number = ? AND head_sha = ? AND job_id <> ?
                        """)
                .param(pr)
                .param(job.headSha().orElse(""))
                .param(job.id().value())
                .query(BigDecimal.class)
                .single();
        return costLedger.capFor(pr).subtract(others).max(BigDecimal.ZERO);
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
                Optional.ofNullable(rs.getString("error")),
                rs.getObject("run_ms") != null ? OptionalLong.of(rs.getLong("run_ms")) : OptionalLong.empty(),
                rs.getObject("slept_ms") != null ? OptionalLong.of(rs.getLong("slept_ms")) : OptionalLong.empty());
    }

    /** What deduplicates two jobs: type, PR, head SHA and params hash (DESIGN §5.3). */
    static String dedupKey(Job job) {
        return job.type().name() + "|" + job.prNumber() + "|" + job.headSha().orElse("") + "|" + job.paramsHash();
    }

    private static String hashParams(String params) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(params.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
