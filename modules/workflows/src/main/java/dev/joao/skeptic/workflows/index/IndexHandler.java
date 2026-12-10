package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.index.JavaIndexer;
import dev.joao.skeptic.index.SourceExport;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.workflows.internal.index.ReportJson;
import dev.joao.skeptic.workflows.internal.index.Trees;
import dev.joao.skeptic.workflows.review.JobLookup;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import javax.sql.DataSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code index} job (DESIGN §5.1, §9.1, §9.2): indexes the job's commit ({@link Job#headSha()}) into
 * {@code index.db}. A deterministic job of two stages:
 *
 * <ol>
 *   <li>{@value #EXPORT}: the commit's {@code .java} files and {@code maven_install.json} written from the main
 *       clone's objects with {@link SourceExport} into {@code <runBaseDir>/<job id>/src}, the payload the file count
 *   <li>{@value #INDEX}: {@link JavaIndexer} over it, in a child JVM or in process ({@link IndexSettings#execution()}),
 *       the payload the run's report as JSON
 * </ol>
 *
 * <p>The job's directory is deleted however the job ends. A job handled again after a restart skips a completed
 * {@value #INDEX} stage, and otherwise exports again, since its directory went with the previous attempt.
 *
 * <p>Deduplicated by commit: the queue keeps one live job per commit (the scheduler's params are always {@code {}}),
 * and a commit that already has a {@code READY} run is not indexed again ({@code index-skipped}). Params
 * {@code {"reindex": true}} index it again, such as after the indexer learnt new facts: the new run replaces the
 * {@code READY} one only once it is {@code READY} itself. Runs are serialised, one at a time per handler, which
 * {@link IndexStore} requires per commit and the memory budget requires overall.
 *
 * <p>Endings: {@code SUCCEEDED} for a {@code READY} run or a skip. {@code FAILED} with a reason starting
 * {@code JOB_NOT_FOUND}, {@code INVALID_PARAMS}, {@code INVALID_COMMIT}, {@code EXPORT_FAILED}, {@code INDEX_FAILED}
 * (the run is {@code FAILED}, and a commit indexed before keeps its earlier facts) or {@code INDEX_PROCESS_FAILED} (the
 * child died, ran out of memory or time: its run is marked failed). A cancel or a shutdown terminates the child, marks
 * its run failed and returns, the queue having recorded the status. Events: {@code index-export},
 * {@code index-started}, {@code index-report}, {@code index-skipped}, {@code index-cancelled}, {@code index-waiting}.
 *
 * <p>The Mac's down time (JOB-2): the export and the child wait until the Mac has been awake for
 * {@link Downtime#MIN_AWAKE}, so a 2 s DarkWake never starts them ({@code index-waiting}), and the child's timeout
 * counts run time on {@link Downtime#nanos()}, never sleep.
 */
public final class IndexHandler implements JobHandler {
    public static final String EXPORT = "export";
    public static final String INDEX = "index";

    /** Reasons and event summaries are cut to this many characters. */
    static final int MAX_REASON = 2048;

    /** How often a job waiting for the Mac to be awake checks again. */
    static final Duration AWAKE_POLL = Duration.ofMillis(250);

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final System.Logger LOG = System.getLogger(IndexHandler.class.getName());

    /**
     * What the handler reads and writes through.
     *
     * @param jobs the job's row, for its commit (normally {@code JobQueue::findById})
     * @param git the main clone's objects, which the export reads
     * @param indexDb {@code index.db}, read for the commit's status and written by an in-process run
     * @param processes starts the child JVM, and javac for an in-process run
     * @param downtime the Mac's down time: the work waits for it to be awake, and the child's timeout is on its
     *     monotonic source (JOB-2)
     */
    public record Ports(
            JobLookup jobs,
            GitObjects git,
            DataSource indexDb,
            ProcessRunner processes,
            JobEvents events,
            Clock clock,
            Downtime downtime) {

        /** Ports on a machine that never sleeps. */
        public Ports(
                JobLookup jobs,
                GitObjects git,
                DataSource indexDb,
                ProcessRunner processes,
                JobEvents events,
                Clock clock) {
            this(jobs, git, indexDb, processes, events, clock, Downtime.none());
        }
    }

    private final IndexSettings settings;
    private final Ports ports;
    private final IndexStore store;
    private final ReentrantLock running = new ReentrantLock();

    public IndexHandler(IndexSettings settings, Ports ports) {
        this.settings = settings;
        this.ports = ports;
        this.store = new IndexStore(ports.indexDb());
    }

    @Override
    public boolean isDeterministic() {
        return true;
    }

    @Override
    public List<String> stages() {
        return List.of(EXPORT, INDEX);
    }

    /**
     * Marks the runs a stopped process left indexing as failed. Call once at start-up, before the queue starts, so a
     * re-queued job never finds its commit indexing. Returns how many.
     */
    public int failInterrupted() {
        return store.failInterrupted(ports.clock().instant());
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        Job row = ports.jobs().find(job).orElseThrow(() -> failed("JOB_NOT_FOUND", "no job " + job));
        boolean reindex = reindex(params);
        CommitSha commit = commit(row);
        Path jobDir = jobDir(job);
        try {
            if (context.isStageComplete(INDEX)) {
                ports.events()
                        .emit(job, "index-skipped", "The index of " + commit.shortHex() + " ended before a restart.");
                return;
            }
            // The queue runs one index at a time (WF4-1): a handler never waits for another index, which would hold
            // a worker. Only a caller outside the queue can find the run taken
            if (!running.tryLock()) {
                throw failed("INDEX_RUNNING", "another index runs: one index runs at a time");
            }
            try {
                index(job, commit, reindex, jobDir, context);
            } finally {
                running.unlock();
            }
        } finally {
            Trees.delete(jobDir);
        }
    }

    /** A job cancelled while queued after a restart: the directory an earlier attempt left goes. */
    @Override
    public void abandoned(JobId job) {
        Trees.delete(jobDir(job));
    }

    private void index(JobId job, CommitSha commit, boolean reindex, Path jobDir, JobContext context) throws Exception {
        Optional<IndexReport> current = store.report(commit);
        if (!reindex && current.isPresent() && current.get().state() == IndexStatus.State.READY) {
            ports.events().emit(job, "index-skipped", commit.shortHex() + " is already indexed.");
            context.completeStage(INDEX, Optional.of(ReportJson.write(current.get())));
            return;
        }
        if (!awake(job, context) || context.isCancelled()) {
            ports.events().emit(job, "index-cancelled", "Cancelled before the export.");
            return;
        }
        Trees.delete(jobDir);
        Path source = Files.createDirectories(jobDir.resolve("src"));
        int files;
        try {
            files = SourceExport.export(ports.git(), commit, source);
        } catch (RuntimeException e) {
            throw failed("EXPORT_FAILED", String.valueOf(e.getMessage()));
        }
        ports.events().emit(job, "index-export", files + " files of " + commit.shortHex() + " exported.");
        context.completeStage(EXPORT, Optional.of(Integer.toString(files)));
        if (!awake(job, context) || context.isCancelled()) {
            ports.events().emit(job, "index-cancelled", "Cancelled after the export.");
            return;
        }
        IndexerConfig config = settings.indexerIn(jobDir);
        ChildJvmIndexer.Result result = switch (settings.execution()) {
            case IndexSettings.ChildJvm child -> {
                ports.events()
                        .emit(
                                job,
                                "index-started",
                                "Indexing " + commit.shortHex() + " in a child JVM, -Xmx" + child.maxHeap() + ".");
                yield new ChildJvmIndexer(ports.processes(), child, ports.downtime()::nanos)
                        .run(commit, source, jobDir, config, context::isCancelled);
            }
            case IndexSettings.InProcess inProcess -> {
                ports.events().emit(job, "index-started", "Indexing " + commit.shortHex() + " in process.");
                yield inProcess(commit, source, config);
            }
        };
        switch (result) {
            case ChildJvmIndexer.Reported reported -> {
                IndexReport report = reported.report();
                ports.events().emit(job, "index-report", cut(ReportJson.summary(report)));
                if (report.state() != IndexStatus.State.READY) {
                    keepLog(job, jobDir);
                    throw failed("INDEX_FAILED", report.error().orElse("the run failed"));
                }
                context.completeStage(INDEX, Optional.of(ReportJson.write(report)));
            }
            case ChildJvmIndexer.Died died -> {
                // Only one run at a time, so the run left indexing is this one. It failed, with why: a scheduler
                // does not index it again by itself (NX-3)
                store.failIndexing(cut(died.reason()), ports.clock().instant());
                ports.events().emit(job, "index-report", cut("FAILED: " + died.reason()));
                keepLog(job, jobDir);
                throw failed("INDEX_PROCESS_FAILED", died.reason());
            }
            case ChildJvmIndexer.Cancelled cancelled -> {
                // Stopped, not failed: the next sync or nightly indexes it again (wave M3b review, NX-3)
                store.failIndexing(IndexStore.CANCELLED, ports.clock().instant());
                ports.events().emit(job, "index-cancelled", "Cancelled: the index process was stopped.");
            }
        }
    }

    /**
     * Waits until the Mac has been awake for {@link Downtime#MIN_AWAKE}: a DarkWake of 2 s, or a wake seconds ago, must
     * not start an export or a child of up to 4 GB that the next sleep stops (JOB-2). The wait itself is monotonic, so
     * it passes only while the Mac is awake.
     *
     * @return false when the job was cancelled meanwhile
     */
    private boolean awake(JobId job, JobContext context) throws InterruptedException {
        boolean announced = false;
        while (ports.downtime().awakeFor().compareTo(Downtime.MIN_AWAKE) < 0) {
            if (context.isCancelled()) {
                return false;
            }
            if (!announced) {
                ports.events()
                        .emit(
                                job,
                                "index-waiting",
                                "Waiting for the Mac to be awake for " + Downtime.MIN_AWAKE.toSeconds()
                                        + " s: it has just woken, maybe only for a DarkWake.");
                announced = true;
            }
            Thread.sleep(AWAKE_POLL);
        }
        return true;
    }

    private ChildJvmIndexer.Result inProcess(CommitSha commit, Path source, IndexerConfig config) {
        try {
            return new ChildJvmIndexer.Reported(
                    new JavaIndexer(ports.indexDb(), ports.processes(), ports.clock(), config).index(commit, source));
        } catch (RuntimeException e) {
            return new ChildJvmIndexer.Died("The index failed: " + e);
        }
    }

    /**
     * Keeps a failed run's child log as {@code <log dir>/<job id>.log}, then the newest {@link IndexSettings#LOGS_KEPT}
     * only (wave M3b review, N20-6): the job's directory goes however the job ends. A log that can't be kept is
     * logged, never a second failure.
     */
    private void keepLog(JobId job, Path jobDir) {
        Path log = jobDir.resolve(ChildJvmIndexer.LOG);
        if (!Files.isRegularFile(log)) {
            return;
        }
        try {
            Path dir = Files.createDirectories(settings.logDir());
            Files.copy(log, dir.resolve(job.value() + ".log"), StandardCopyOption.REPLACE_EXISTING);
            List<Path> logs;
            try (Stream<Path> files = Files.list(dir)) {
                logs = files.filter(p -> p.getFileName().toString().endsWith(".log"))
                        .sorted(Comparator.comparing((Path p) -> p.getFileName().toString())
                                .reversed())
                        .toList();
            }
            for (Path older : logs.subList(Math.min(IndexSettings.LOGS_KEPT, logs.size()), logs.size())) {
                Files.deleteIfExists(older);
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not keep the log of index job " + job, e);
        }
    }

    private Path jobDir(JobId job) {
        Path base = settings.runBaseDir().toAbsolutePath().normalize();
        Path dir = base.resolve(job.value()).normalize();
        if (!base.equals(dir.getParent())) {
            throw new IllegalStateException("A job id that is not a directory name: " + job);
        }
        return dir;
    }

    private static CommitSha commit(Job row) throws JobOutcomeException {
        String sha = row.headSha().orElse("");
        try {
            return CommitSha.of(sha);
        } catch (IllegalArgumentException e) {
            throw failed("INVALID_COMMIT", "an index job needs a full commit sha as its head, got '" + cut(sha) + "'");
        }
    }

    /**
     * Whether the params ask for a re-index: empty, {@code {}} or {@code {"reindex": false}} don't,
     * {@code {"reindex": true}} does.
     */
    static boolean reindex(String params) throws JobOutcomeException {
        if (params.isBlank()) {
            return false;
        }
        JsonNode node;
        try {
            node = JSON.readTree(params);
        } catch (JacksonException e) {
            throw failed("INVALID_PARAMS", "params are not JSON: " + cut(params));
        }
        if (!node.isObject()) {
            throw failed("INVALID_PARAMS", "params must be a JSON object, got " + cut(params));
        }
        for (String name : node.propertyNames()) {
            if (!name.equals("reindex")) {
                throw failed("INVALID_PARAMS", "unknown param '" + cut(name) + "': an index takes only reindex");
            }
        }
        JsonNode reindex = node.get("reindex");
        if (reindex == null) {
            return false;
        }
        if (!reindex.isBoolean()) {
            throw failed("INVALID_PARAMS", "reindex must be true or false, got " + cut(reindex.toString()));
        }
        return reindex.booleanValue();
    }

    private static JobOutcomeException failed(String code, String reason) {
        return new JobOutcomeException(JobOutcome.failed(cut(code + ": " + reason)));
    }

    static String cut(String text) {
        return text.length() <= MAX_REASON ? text : text.substring(0, MAX_REASON - 3) + "...";
    }
}
