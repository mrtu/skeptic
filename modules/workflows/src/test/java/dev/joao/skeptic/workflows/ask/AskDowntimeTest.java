package dev.joao.skeptic.workflows.ask;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobsModule;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Mac's down time and an ask (JOB-2, THR-4): {@code claude} never starts in a DarkWake, and the Mac's sleep never
 * counts against {@code skeptic.ask.max-duration}. The monotonic source is the test's, and a sleep is the wall clock
 * moving alone.
 */
class AskDowntimeTest {
    @TempDir
    java.nio.file.Path temp;

    private AskHarness h;
    private FindingKey finding;
    private String message;
    private final AtomicLong nanos = new AtomicLong(1_000_000_000_000L);

    @BeforeEach
    void setUp() throws Exception {
        h = new AskHarness(temp);
        finding = h.reviewed();
        message = h.userMessage(finding, "Is this right?", Optional.empty());
        h.downtime = JobsModule.downtime(h.clock, nanos::get);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    /** The Mac slept for ten minutes and has just woken: awake for no time yet. */
    private void justWoken() {
        h.downtime.check();
        h.clock.advance(Duration.ofMinutes(10));
        assertThat(h.downtime.check()).isPresent();
        assertThat(h.downtime.awakeFor()).isLessThan(Downtime.MIN_AWAKE);
    }

    private boolean waiting(JobId job) {
        return h.events.types(job).contains("ask-waiting");
    }

    @Test
    void anAskWaitsUntilTheMacHasBeenAwakeForAMinuteBeforeClaudeStarts() throws Exception {
        justWoken();
        h.scenario("ask-reply");
        JobId job = h.job(finding, message);
        Thread waker = new Thread(() -> {
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (!waiting(job) && System.nanoTime() < deadline) {
                LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
            }
            // No claude while the Mac has been awake for less than a minute
            LockSupport.parkNanos(Duration.ofMillis(500).toNanos());
            try {
                assertThat(h.calls()).isEmpty();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            nanos.addAndGet(Duration.ofSeconds(61).toNanos());
        });
        waker.start();

        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), new TestAskContext());
        waker.join();

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(waiting(job)).isTrue();
        assertThat(h.calls()).hasSize(1);
    }

    @Test
    void aCancelWhileWaitingForTheMacEndsTheAskWithoutClaude() throws Exception {
        justWoken();
        h.scenario("ask-reply");
        JobId job = h.job(finding, message);
        TestAskContext context = new TestAskContext();
        Thread canceller = new Thread(() -> {
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (!waiting(job) && System.nanoTime() < deadline) {
                LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
            }
            context.cancel();
        });
        canceller.start();

        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), context);
        canceller.join();

        assertThat(outcome.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(h.calls()).isEmpty();
    }

    @Test
    void theMacsSleepDoesNotCountAgainstTheMaximumDuration() throws Exception {
        // The monotonic source stands still: every wall-clock second of the call is the Mac asleep
        h.maxDuration = Duration.ofSeconds(1);
        h.scenario("ask-slow");
        JobId job = h.job(finding, message);
        TestAskContext context = new TestAskContext();
        Thread canceller = new Thread(() -> {
            LockSupport.parkNanos(Duration.ofSeconds(3).toNanos());
            context.cancel();
        });
        canceller.start();

        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), context);
        canceller.join();

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void runTimeOnTheMonotonicClockPastTheMaximumStopsTheCall() throws Exception {
        h.maxDuration = Duration.ofSeconds(30);
        h.scenario("ask-slow");
        JobId job = h.job(finding, message);
        Thread clock = new Thread(() -> {
            // Thirty-one seconds of run time pass in a moment
            LockSupport.parkNanos(Duration.ofSeconds(1).toNanos());
            nanos.addAndGet(Duration.ofSeconds(31).toNanos());
        });
        clock.start();

        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), new TestAskContext());
        clock.join();

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("TIMED_OUT");
    }
}
