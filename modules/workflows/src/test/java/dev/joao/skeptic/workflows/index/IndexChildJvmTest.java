package dev.joao.skeptic.workflows.index;

import static dev.joao.skeptic.workflows.index.IndexHarness.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.jobs.JobOutcomeException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The index handler with a real child JVM: the real launcher, and children that report a failure, crash, run out of
 * memory, hang past the timeout or get cancelled. Whatever happens, a commit's earlier {@code READY} facts stay, a
 * run the child left indexing is marked failed, the child is gone and so is the job's directory.
 */
class IndexChildJvmTest {
    private static final SymbolId WAVE = SymbolId.of("io.x.Hello#wave()");
    private static final Duration LONG = IndexSettings.ChildJvm.DEFAULT_TIMEOUT;

    @TempDir
    Path temp;

    private IndexHarness h;

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    @Test
    void theChildIndexesTheCommitIntoTheSharedIndexDb() throws Exception {
        h = new IndexHarness(temp);
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());
        IndexJobContext context = new IndexJobContext();

        h.handler(h.child(TestIndexMains.Real.class, "256m", LONG)).handle(job, "{}", context);

        IndexReport report = h.store().report(head).orElseThrow();
        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.startedAt()).isEqualTo(TestIndexMains.NOW);
        assertThat(h.facts().symbol(head, WAVE)).isPresent();
        assertThat(context.stages()).containsOnlyKeys(IndexHandler.EXPORT, IndexHandler.INDEX);
        assertThat(h.events.types(job)).containsExactly("index-export", "index-started", "index-report");
        assertThat(h.jobDir(job)).doesNotExist();
        assertThat(h.child(TestIndexMains.Real.class, "256m", LONG).logDir())
                .as("a ready run keeps no log")
                .doesNotExist();
    }

    /**
     * Wave M3b review, N20-6: the child's stdout lived only in the job's directory, deleted however the job ended, so
     * a failed index left only 4 KiB of stderr. A failed run's log is kept under the log directory, the newest few.
     */
    @Test
    void aFailedRunKeepsItsLogTheNewestFewOnly() throws Exception {
        h = new IndexHarness(temp);
        IndexSettings settings = h.child(TestIndexMains.Crash.class, "64m", LONG);
        Files.createDirectories(settings.logDir());
        for (int i = 0; i < IndexSettings.LOGS_KEPT + 2; i++) {
            Files.writeString(settings.logDir().resolve("01J0000000000000000000%04d.log".formatted(i)), "older");
        }
        JobId job = h.job(h.sha("head").hex());

        assertThatThrownBy(() -> h.handler(settings).handle(job, "{}", new IndexJobContext()))
                .isInstanceOf(JobOutcomeException.class);

        Path kept = settings.logDir().resolve(job.value() + ".log");
        assertThat(kept).content().contains("the index starts and reads its arguments");
        try (var logs = Files.list(settings.logDir())) {
            assertThat(logs.toList()).hasSize(IndexSettings.LOGS_KEPT).contains(kept);
        }
        assertThat(h.jobDir(job)).doesNotExist();
        assertThat(IndexSettings.LOG_BYTES).isLessThanOrEqualTo(16L * 1024 * 1024);
    }

    /** Wave UXa review, F22-8: the child's log is capped, so a chatty child can't fill the disk. */
    @Test
    void aChildThatPrintsMoreThanTheLogKeepsIsCutAtTheCap() throws Exception {
        h = new IndexHarness(temp);
        IndexSettings settings = h.child(TestIndexMains.Chatty.class, "64m", LONG);
        JobId job = h.job(h.sha("head").hex());

        assertThatThrownBy(() -> h.handler(settings).handle(job, "{}", new IndexJobContext()))
                .isInstanceOf(JobOutcomeException.class);

        Path kept = settings.logDir().resolve(job.value() + ".log");
        assertThat(kept).exists();
        assertThat(Files.size(kept)).isEqualTo(IndexSettings.LOG_BYTES);
    }

    @Test
    void aFailedRunFailsTheJobAndKeepsTheEarlierReadyFacts() throws Exception {
        h = new IndexHarness(temp);
        CommitSha head = indexedHead();
        JobId job = h.job(head.hex());

        assertThatThrownBy(() -> h.handler(h.child(TestIndexMains.FailedReport.class, "64m", LONG))
                        .handle(job, "{\"reindex\": true}", new IndexJobContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason()).isEqualTo("INDEX_FAILED: synthetic failure"));

        assertReadyFactsKept(head);
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void aChildThatRunsOutOfMemoryFailsTheJobAndItsRunIsMarkedFailed() {
        h = new IndexHarness(temp);
        CommitSha head = indexedHead();
        JobId job = h.job(head.hex());

        assertThatThrownBy(() -> h.handler(h.child(TestIndexMains.OutOfMemory.class, "64m", LONG))
                        .handle(job, "{\"reindex\": true}", new IndexJobContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason())
                                .startsWith("INDEX_PROCESS_FAILED: The index process ran out of memory (-Xmx64m)"));

        assertReadyFactsKept(head);
        assertNothingIndexing();
        // A child that died failed: its reason is kept, so the scheduler does not index it again by itself (NX-3)
        assertThat(failedRuns()).singleElement().asString().startsWith("The index process ran out of memory");
        assertThat(h.events.types(job)).contains("index-report");
    }

    @Test
    void aChildThatExitsWithoutAReportFailsTheJobWithItsStderr() {
        h = new IndexHarness(temp);
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());

        assertThatThrownBy(() -> h.handler(h.child(TestIndexMains.Crash.class, "64m", LONG))
                        .handle(job, "{}", new IndexJobContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason())
                                .isEqualTo("INDEX_PROCESS_FAILED: The index process exited with status 1 without a"
                                        + " report: boom: the index could not start"));
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void aChildPastItsTimeoutIsStoppedAndItsRunMarkedFailed() throws Exception {
        h = new IndexHarness(temp);
        CommitSha head = indexedHead();
        JobId job = h.job(head.hex());

        assertThatThrownBy(() -> h.handler(h.child(TestIndexMains.Hanging.class, "64m", Duration.ofSeconds(3)))
                        .handle(job, "{\"reindex\": true}", new IndexJobContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason())
                                .isEqualTo("INDEX_PROCESS_FAILED: The index ran longer than PT3S and was stopped."));

        assertReadyFactsKept(head);
        assertNothingIndexing();
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void aCancelStopsTheChildMarksItsRunFailedAndReturns() throws Exception {
        h = new IndexHarness(temp);
        CommitSha head = indexedHead();
        JobId job = h.job(head.hex());
        IndexJobContext context = new IndexJobContext();
        IndexHandler handler = h.handler(h.child(TestIndexMains.Hanging.class, "64m", LONG));

        CompletableFuture<Void> run = runAsync(handler, job, "{\"reindex\": true}", context);
        long pid = childPid(job);
        // The child's stderr is read on a platform thread, which getAllStackTraces lists and a virtual one it does not
        // (wave M3b review, N20-7)
        assertThat(Thread.getAllStackTraces().keySet())
                .anySatisfy(t -> assertThat(t.getName()).isEqualTo("index-stderr-" + pid));
        context.cancel();
        run.get();

        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(java.util.Optional.of(true));
        assertThat(h.events.types(job)).endsWith("index-cancelled");
        assertThat(context.stages()).containsOnlyKeys(IndexHandler.EXPORT);
        assertReadyFactsKept(head);
        assertNothingIndexing();
        // The child began its run before it hung: marked failed, its rows gone
        // Cancelled, not failed: the next sync or nightly indexes it again (wave M3b review, NX-3)
        assertThat(failedRuns()).containsExactly(dev.joao.skeptic.index.IndexStore.CANCELLED);
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void aSecondIndexBesideTheFirstEndsAtOnceRatherThanHoldAWorker() throws Exception {
        // Wave M3 review, WF4-1: the queue runs one index at a time. A handler never waits for another index, so a
        // second one run beside it (outside the queue) fails at once and starts no child
        h = new IndexHarness(temp);
        IndexHandler handler = h.handler(h.child(TestIndexMains.Hanging.class, "64m", LONG));
        JobId first = h.job(h.sha("head").hex());
        IndexJobContext firstContext = new IndexJobContext();
        CompletableFuture<Void> firstRun = runAsync(handler, first, "{}", firstContext);
        childPid(first);

        JobId second = h.job(h.sha("base").hex());
        IndexJobContext secondContext = new IndexJobContext();
        CompletableFuture<Void> secondRun = runAsync(handler, second, "{}", secondContext);

        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                        () -> secondRun.get(10, java.util.concurrent.TimeUnit.SECONDS)))
                .hasCauseInstanceOf(dev.joao.skeptic.jobs.JobOutcomeException.class)
                .cause()
                .hasMessageContaining("INDEX_RUNNING: another index runs");
        assertThat(h.events.types(second)).doesNotContain("index-waiting", "index-started");
        assertThat(secondContext.stages()).isEmpty();
        assertThat(firstRun).isNotDone();
        firstContext.cancel();
        firstRun.get();
    }

    @Test
    void theChildIsStartedWithTheHeapCapAndTheLauncherArguments() {
        h = new IndexHarness(temp);
        IndexSettings settings = h.child(TestIndexMains.Real.class, "3g", LONG);
        IndexSettings.ChildJvm child = (IndexSettings.ChildJvm) settings.execution();
        Path jobDir = temp.resolve("runs/job");

        List<String> command = new ChildJvmIndexer(dev.joao.skeptic.cli.ProcessRunners.jdk(), child, System::nanoTime)
                .command(
                        h.sha("head"),
                        jobDir.resolve("src"),
                        jobDir.resolve("report.json"),
                        settings.indexerIn(jobDir));

        assertThat(command)
                .startsWith(child.java().toString(), "-Xmx3g", "-XX:+ExitOnOutOfMemoryError", "-XX:TieredStopAtLevel=1")
                .containsSubsequence("-cp", child.classpath(), TestIndexMains.Real.class.getName())
                .containsSubsequence("--commit", h.sha("head").hex())
                .containsSubsequence("--db", h.indexDb.file().toString())
                .containsSubsequence("--work", jobDir.resolve("work").toString());
    }

    @Test
    void theStderrTailKeepsTheLastBytes() {
        byte[] text = ("x".repeat(ChildJvmIndexer.STDERR_TAIL * 3) + "the end").getBytes(StandardCharsets.UTF_8);
        ChildJvmIndexer.StderrTail tail = new ChildJvmIndexer.StderrTail(new java.io.ByteArrayInputStream(text) {
            @Override
            public synchronized int read(byte[] b, int off, int len) {
                // Short reads, so the tail is kept across many appends
                return super.read(b, off, Math.min(len, 1000));
            }
        });

        tail.run();

        assertThat(tail.text()).hasSize(ChildJvmIndexer.STDERR_TAIL).endsWith("xthe end");
    }

    /** The head indexed in process, so a later failure has earlier facts to keep. */
    private CommitSha indexedHead() {
        CommitSha head = h.sha("head");
        try {
            h.handler(h.inProcess()).handle(h.job(head.hex()), "{}", new IndexJobContext());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        assertThat(h.store().report(head).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        return head;
    }

    private void assertReadyFactsKept(CommitSha head) {
        assertThat(h.store().report(head).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        assertThat(h.facts().symbol(head, WAVE)).isPresent();
    }

    private void assertNothingIndexing() {
        assertThat(h.indexDb
                        .jdbc()
                        .sql("SELECT count(*) FROM commit_index WHERE status = 'INDEXING'")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    /** The errors of the failed runs, oldest first. */
    private java.util.List<String> failedRuns() {
        return h.indexDb
                .jdbc()
                .sql("SELECT error FROM commit_index WHERE status = 'FAILED' ORDER BY id")
                .query(String.class)
                .list();
    }

    /** Waits for the hanging child to start and returns its pid. */
    private long childPid(JobId job) throws Exception {
        Path started = h.jobDir(job).resolve("report.json.started");
        await("the child to start", () -> Files.isRegularFile(started) && size(started) > 0);
        return Long.parseLong(Files.readString(started).strip());
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (java.io.IOException e) {
            return 0;
        }
    }

    private static CompletableFuture<Void> runAsync(
            IndexHandler handler, JobId job, String params, IndexJobContext context) {
        return CompletableFuture.runAsync(
                () -> {
                    try {
                        handler.handle(job, params, context);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                },
                task -> Thread.ofPlatform().start(task));
    }
}
