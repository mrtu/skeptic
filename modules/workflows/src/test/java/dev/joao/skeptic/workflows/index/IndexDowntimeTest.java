package dev.joao.skeptic.workflows.index;

import static dev.joao.skeptic.workflows.index.IndexHarness.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.jobs.JobsModule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The index job across the Mac's sleep (JOB-2): its child never starts in a DarkWake, and its timeout counts run time
 * only, never sleep. The down time's clocks are the test's.
 */
class IndexDowntimeTest {
    private static final Duration LONG = IndexSettings.ChildJvm.DEFAULT_TIMEOUT;

    @TempDir
    Path temp;

    private IndexHarness h;
    private final MutableClock wall = new MutableClock(Instant.parse("2026-12-10T03:41:00Z"));
    private final AtomicLong nanos = new AtomicLong(9_000_000_000L);
    private final Downtime downtime = JobsModule.downtime(wall, nanos::get);

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.close();
        }
    }

    /** pmset's DarkWake: asleep 16 minutes, then 2 s awake, and a check sees the wake. */
    private void darkWake() {
        downtime.check();
        wall.advance(Duration.ofMinutes(16));
        downtime.check();
        wall.advance(Duration.ofSeconds(2));
        nanos.addAndGet(Duration.ofSeconds(2).toNanos());
    }

    @Test
    void theIndexWaitsInADarkWakeAndRunsOnceTheMacHasBeenAwakeForAMinute() throws Exception {
        h = new IndexHarness(temp);
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());
        darkWake();

        CompletableFuture<Void> run = runAsync(
                h.handler(h.child(TestIndexMains.Real.class, "256m", LONG), downtime), job, new IndexJobContext());
        await("the wait to be announced", () -> h.events.types(job).contains("index-waiting"));
        // Longer than the handler's poll: still waiting, nothing exported, no child
        LockSupport.parkNanos(IndexHandler.AWAKE_POLL.multipliedBy(3).toNanos());
        assertThat(run).isNotDone();
        assertThat(h.events.types(job)).containsExactly("index-waiting");
        assertThat(h.jobDir(job)).doesNotExist();

        wall.advance(Downtime.MIN_AWAKE);
        nanos.addAndGet(Downtime.MIN_AWAKE.toNanos());
        run.get();

        assertThat(h.store().report(head).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        assertThat(h.events.types(job))
                .containsExactly("index-waiting", "index-export", "index-started", "index-report");
    }

    @Test
    void anIndexOnAnAwakeMacDoesNotWait() throws Exception {
        h = new IndexHarness(temp);
        CommitSha head = h.sha("head");
        JobId job = h.job(head.hex());

        h.handler(h.child(TestIndexMains.Real.class, "256m", LONG), downtime).handle(job, "{}", new IndexJobContext());

        assertThat(h.events.types(job)).containsExactly("index-export", "index-started", "index-report");
    }

    @Test
    void aCancelWhileWaitingForTheWakeEndsWithoutAChild() throws Exception {
        h = new IndexHarness(temp);
        JobId job = h.job(h.sha("head").hex());
        darkWake();
        IndexJobContext context = new IndexJobContext();

        CompletableFuture<Void> run =
                runAsync(h.handler(h.child(TestIndexMains.Real.class, "256m", LONG), downtime), job, context);
        await("the wait to be announced", () -> h.events.types(job).contains("index-waiting"));
        context.cancel();
        run.get();

        assertThat(h.events.types(job)).containsExactly("index-waiting", "index-cancelled");
        assertThat(context.stages()).isEmpty();
        assertThat(h.jobDir(job)).doesNotExist();
    }

    @Test
    void theChildsTimeoutCountsRunTimeOnlyNeverSleep() throws Exception {
        h = new IndexHarness(temp);
        JobId job = h.job(h.sha("head").hex());
        IndexJobContext context = new IndexJobContext();
        // A timeout of one second, and the Mac asleep for hours while the child hangs: the monotonic source stands
        // still
        IndexHandler handler = h.handler(h.child(TestIndexMains.Hanging.class, "64m", Duration.ofSeconds(1)), downtime);

        CompletableFuture<Void> run = runAsync(handler, job, context);
        Path started = h.jobDir(job).resolve("report.json.started");
        await("the child to start", () -> Files.isRegularFile(started));
        wall.advance(Duration.ofHours(3));
        LockSupport.parkNanos(Duration.ofSeconds(2).toNanos());

        assertThat(run).as("not stopped by the sleep").isNotDone();

        // Run time now passes the timeout
        nanos.addAndGet(Duration.ofSeconds(2).toNanos());
        assertThatThrownBy(run::get)
                .isInstanceOf(ExecutionException.class)
                .hasRootCauseInstanceOf(JobOutcomeException.class)
                .rootCause()
                .hasMessageContaining("ran longer than PT1S");
    }

    private static CompletableFuture<Void> runAsync(IndexHandler handler, JobId job, IndexJobContext context) {
        return CompletableFuture.runAsync(
                () -> {
                    try {
                        handler.handle(job, "{}", context);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                },
                task -> Thread.ofPlatform().start(task));
    }
}
