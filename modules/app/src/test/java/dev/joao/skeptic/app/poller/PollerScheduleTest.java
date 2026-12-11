package dev.joao.skeptic.app.poller;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.GitHubCli;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.jobs.Downtime;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * {@link PollerSchedule}: polls when the {@link java.time.Clock} reaches the due time, every interval after, and keeps
 * going through failures. The tests arm the schedule and tick it by hand, so nothing races a thread or waits.
 */
class PollerScheduleTest {

    static final Duration TEN = Duration.ofMinutes(10);
    static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");

    final MutableClock clock = new MutableClock(T0);
    final ScriptedProcessRunner gh = new ScriptedProcessRunner().on(cmd("gh", "search", "prs"), ProcessResult.ok("[]"));
    final AtomicBoolean available = new AtomicBoolean(true);

    PollerSchedule schedule(ScriptedProcessRunner runner) {
        return new PollerSchedule(poller(runner), clock, TEN, downtime());
    }

    static PrPoller poller(ScriptedProcessRunner runner) {
        return new PrPoller(
                new GitHubCli(runner),
                new InMemoryPrSnapshots(),
                () -> {
                    throw new AssertionError("nothing to enqueue");
                },
                new PrPoller.Settings(PrPollerTest.REPO, PrPollerTest.WORK));
    }

    Downtime downtime() {
        return (Downtime) Proxy.newProxyInstance(
                Downtime.class.getClassLoader(), new Class<?>[] {Downtime.class}, (proxy, method, args) -> {
                    if (method.getName().equals("isAvailable")) {
                        return available.get();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    long searches(ScriptedProcessRunner runner) {
        return runner.calls().stream()
                .filter(spec -> spec.command().contains("search"))
                .count();
    }

    @Test
    void ticksFollowTheClock() {
        PollerSchedule schedule = schedule(gh);
        assertThat(schedule.tick()).as("not armed").isEmpty();
        assertThat(searches(gh)).isZero();

        schedule.arm();
        assertThat(schedule.tick()).as("the first poll is due at once").isPresent();
        assertThat(schedule.due()).contains(T0.plus(TEN));

        clock.advance(Duration.ofMinutes(5));
        assertThat(schedule.tick()).isEmpty();
        clock.advance(Duration.ofMinutes(4).plusSeconds(59));
        assertThat(schedule.tick()).isEmpty();
        assertThat(searches(gh)).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        assertThat(schedule.tick()).isPresent();
        assertThat(searches(gh)).isEqualTo(2);
        assertThat(schedule.due()).contains(T0.plus(TEN).plus(TEN));

        clock.advance(Duration.ofHours(3));
        assertThat(schedule.tick())
                .as("a long sleep polls once, not once per missed interval")
                .isPresent();
        assertThat(schedule.tick()).isEmpty();
        assertThat(searches(gh)).isEqualTo(3);
        assertThat(schedule.due()).contains(clock.instant().plus(TEN));
    }

    @Test
    void aFailingPollIsLoggedAndTheNextOneStillComes() {
        ScriptedProcessRunner failing =
                new ScriptedProcessRunner().on(cmd("gh", "search", "prs"), ProcessResult.failed(1, "rate limited"));
        PollerSchedule schedule = schedule(failing);
        schedule.arm();

        Optional<PrPoller.Poll> poll = schedule.tick();
        assertThat(poll).hasValueSatisfying(p -> assertThat(p.failures()).isNotEmpty());
        clock.advance(TEN);
        assertThat(schedule.tick()).isPresent();
        assertThat(searches(failing)).isEqualTo(2);
    }

    @Test
    void aRunnerThatThrowsIsAFailedPollAndTheNextOneStillComes() {
        ScriptedProcessRunner broken = new ScriptedProcessRunner().on(cmd("gh", "search", "prs"), spec -> {
            throw new IllegalStateException("boom");
        });
        PollerSchedule schedule = schedule(broken);
        schedule.arm();
        assertThat(schedule.tick())
                .hasValueSatisfying(p -> assertThat(p.failures()).isNotEmpty());
        clock.advance(TEN);
        assertThat(schedule.tick()).isPresent();
    }

    @Test
    void aDuePollWaitsForTheMacToBeAvailable() {
        PollerSchedule schedule = schedule(gh);
        available.set(false);
        schedule.arm();

        assertThat(schedule.tick()).isEmpty();
        clock.advance(Duration.ofMinutes(30));
        assertThat(schedule.tick()).isEmpty();
        assertThat(searches(gh)).isZero();

        available.set(true);
        assertThat(schedule.tick()).as("still due").isPresent();
        assertThat(schedule.due()).contains(clock.instant().plus(TEN));
    }

    @Test
    void aClockSetBackRestartsTheInterval() {
        PollerSchedule schedule = schedule(gh);
        schedule.arm();
        schedule.tick();

        clock.set(T0.minus(Duration.ofHours(1)));
        assertThat(schedule.tick()).isEmpty();
        clock.advance(Duration.ofMinutes(9));
        assertThat(schedule.tick()).isEmpty();
        clock.advance(Duration.ofMinutes(1));
        assertThat(schedule.tick()).isPresent();
        assertThat(searches(gh)).isEqualTo(2);
    }

    @Test
    void startRunsATickingThreadAndStopEndsIt() throws InterruptedException {
        PollerSchedule schedule = schedule(gh);
        schedule.start();
        try {
            assertThat(schedule.isRunning()).isTrue();
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (searches(gh) == 0 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(searches(gh)).as("the thread's first tick polls").isEqualTo(1);
        } finally {
            schedule.stop();
        }
        assertThat(schedule.isRunning()).isFalse();
        assertThat(schedule.due()).isEmpty();
        clock.advance(Duration.ofHours(1));
        assertThat(schedule.tick()).as("stopped").isEmpty();
    }

    @Test
    void theIntervalIsPositive() {
        assertThatThrownBy(() -> new PollerSchedule(poller(gh), clock, Duration.ZERO, downtime()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
