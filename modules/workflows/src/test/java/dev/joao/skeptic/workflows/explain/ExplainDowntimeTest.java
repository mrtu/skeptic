package dev.joao.skeptic.workflows.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobsModule;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Mac's down time and an explanation (JOB-2, AI-9): {@code claude} never starts in a DarkWake, the Mac's sleep
 * never counts against {@code skeptic.explain.max-duration}, and run time on the monotonic clock does. The monotonic
 * source is the test's, and a sleep is the wall clock moving alone.
 */
class ExplainDowntimeTest {
    @TempDir
    java.nio.file.Path temp;

    private ExplainHarness h;
    private final AtomicLong nanos = new AtomicLong(1_000_000_000_000L);

    @BeforeEach
    void setUp() throws Exception {
        h = new ExplainHarness(temp);
        h.downtime = JobsModule.downtime(h.clock, nanos::get);
        // The token's validity is measured on the same source as the run's, as in the app
        h.monotonic.set(nanos::get);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private boolean waiting(JobId job) {
        return h.events.types(job).contains("explain-waiting");
    }

    @Test
    void anExplanationWaitsUntilTheMacHasBeenAwakeForAMinute() throws Exception {
        h.downtime.check();
        h.clock.advance(Duration.ofMinutes(10));
        assertThat(h.downtime.check()).isPresent();
        JobId job = h.requestedJob();
        Thread waker = new Thread(() -> {
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (!waiting(job) && System.nanoTime() < deadline) {
                LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
            }
            LockSupport.parkNanos(Duration.ofMillis(500).toNanos());
            try {
                assertThat(h.args()).isEmpty();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            nanos.addAndGet(Duration.ofSeconds(61).toNanos());
        });
        waker.start();

        ExplainOutcome outcome = h.run(job, new TestExplainContext());
        waker.join();

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(waiting(job)).isTrue();
        assertThat(h.args()).isPresent();
    }

    @Test
    void theMacsSleepDoesNotCountAgainstTheMaximumDuration() throws Exception {
        // The monotonic source stands still: every wall-clock second of the call is the Mac asleep. The scenario
        // pauses four seconds, four times the maximum, and still ends with its explanation
        h.maxDuration = Duration.ofSeconds(1);
        h.scenario("explain-slow");
        JobId job = h.requestedJob();

        ExplainOutcome outcome = h.run(job, new TestExplainContext());

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(h.explanations.ofJob(job).orElseThrow().stories()).isNotEmpty();
    }

    @Test
    void runTimeOnTheMonotonicClockPastTheMaximumStopsTheCall() throws Exception {
        h.maxDuration = Duration.ofSeconds(30);
        h.scenario("explain-slow");
        JobId job = h.requestedJob();
        Thread clock = new Thread(() -> {
            LockSupport.parkNanos(Duration.ofSeconds(1).toNanos());
            nanos.addAndGet(Duration.ofSeconds(31).toNanos());
        });
        clock.start();

        ExplainOutcome outcome = h.run(job, new TestExplainContext());
        clock.join();

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("TIMED_OUT");
        assertThat(h.explanations.ofJob(job).orElseThrow().reasonCode()).contains("TIMED_OUT");
    }

    @Test
    void aShutdownMidRunEndsInterruptedAndIsNotResumed() throws Exception {
        h.scenario("explain-slow");
        JobId job = h.requestedJob();
        TestExplainContext context = new TestExplainContext();
        Thread stopper = new Thread(() -> {
            LockSupport.parkNanos(Duration.ofSeconds(1).toNanos());
            context.shutDown();
        });
        stopper.start();

        ExplainOutcome outcome = h.run(job, context);
        stopper.join();

        assertThat(outcome.status()).isEqualTo(JobStatus.INTERRUPTED);
        // The request was claimed: running the job again does not run it twice
        assertThat(h.run(job, new TestExplainContext()).code()).contains("ALREADY_RAN");
    }

    static {
        // Downtime.MIN_AWAKE is a minute: the waker above moves the monotonic source past it
        assertThat(Downtime.MIN_AWAKE).isLessThan(Duration.ofSeconds(61));
    }
}
