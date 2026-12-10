package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Sleep told from load by the monotonic clock against the wall clock (JOB-2). Both clocks are the test's: nothing
 * sleeps, nothing waits.
 */
class DowntimeTest {
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T03:00:00Z"));
    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);
    private final Downtime downtime = JobsModule.downtime(db.dataSource(), clock, nanos::get);

    @AfterEach
    void tearDown() {
        db.close();
    }

    /** Both clocks move: the machine was awake, loaded or not. */
    private void awake(Duration duration) {
        clock.advance(duration);
        nanos.addAndGet(duration.toNanos());
    }

    /** Only the wall clock moves: the Mac slept. */
    private void asleep(Duration duration) {
        clock.advance(duration);
    }

    @Test
    void aWallClockJumpBeyondTheMonotonicDeltaIsASleepFromAToB() {
        downtime.check();
        Instant before = clock.instant();
        awake(Duration.ofSeconds(4));
        asleep(Duration.ofMinutes(47));
        awake(Duration.ofSeconds(1));

        Optional<Downtime.Sleep> sleep = downtime.check();

        assertThat(sleep).isPresent();
        assertThat(sleep.get().length()).isEqualTo(Duration.ofMinutes(47));
        assertThat(sleep.get().to()).isEqualTo(clock.instant());
        assertThat(sleep.get().from()).isEqualTo(clock.instant().minus(Duration.ofMinutes(47)));
        assertThat(sleep.get().from()).isAfterOrEqualTo(before);
        assertThat(downtime.sleptSoFar()).isEqualTo(Duration.ofMinutes(47));
    }

    @Test
    void loadMovesBothClocksAndIsNoSleep() {
        downtime.check();
        // A tick held up for minutes by a loaded machine: both clocks advance alike
        awake(Duration.ofMinutes(12));

        assertThat(downtime.check()).isEmpty();
        assertThat(downtime.sleptSoFar()).isZero();
    }

    @Test
    void aGapAtTheThresholdIsNoSleepAndOneJustOverIs() {
        downtime.check();
        asleep(Downtime.SLEEP_THRESHOLD);
        assertThat(downtime.check()).isEmpty();

        asleep(Downtime.SLEEP_THRESHOLD.plusMillis(1));
        assertThat(downtime.check()).map(Downtime.Sleep::length).hasValue(Downtime.SLEEP_THRESHOLD.plusMillis(1));
    }

    @Test
    void theWallClockSetBackIsNoSleepAndTheNextTickStartsAfresh() {
        downtime.check();
        clock.advance(Duration.ofHours(-2));
        assertThat(downtime.check()).isEmpty();
        awake(Duration.ofSeconds(10));
        assertThat(downtime.check()).isEmpty();
        assertThat(downtime.sleptSoFar()).isZero();
    }

    @Test
    void eachSleepIsRecordedAsASystemEvent() {
        downtime.check();
        asleep(Duration.ofMinutes(16));
        awake(Duration.ofSeconds(2));
        downtime.check();
        asleep(Duration.ofMinutes(30));
        downtime.check();

        List<Downtime.SystemEvent> events = downtime.recent(10);

        assertThat(events).extracting(Downtime.SystemEvent::kind).containsExactly("SLEEP", "SLEEP");
        assertThat(events.get(0).to()).hasValue(clock.instant());
        assertThat(Duration.between(events.get(0).from(), events.get(0).to().orElseThrow()))
                .isEqualTo(Duration.ofMinutes(30));
        assertThat(Duration.between(events.get(1).from(), events.get(1).to().orElseThrow()))
                .isEqualTo(Duration.ofMinutes(16));
        assertThat(downtime.recent(1)).hasSize(1);
    }

    @Test
    void listenersHearOfEachSleep() {
        List<Downtime.Sleep> heard = new ArrayList<>();
        downtime.onSleep(heard::add);
        downtime.check();
        asleep(Duration.ofMinutes(5));
        downtime.check();
        awake(Duration.ofMinutes(5));
        downtime.check();

        assertThat(heard).extracting(Downtime.Sleep::length).containsExactly(Duration.ofMinutes(5));
    }

    @Test
    void atStartTheMachineCountsAsAwakeForAMinuteAlready() {
        assertThat(downtime.awakeFor()).isEqualTo(Downtime.MIN_AWAKE);
        awake(Duration.ofSeconds(30));
        assertThat(downtime.awakeFor()).isEqualTo(Downtime.MIN_AWAKE.plusSeconds(30));
        assertThat(downtime.isAvailable()).isTrue();
    }

    @Test
    void aDarkWakeOfTwoSecondsIsNotAvailableAndAMinuteAwakeIs() {
        downtime.check();
        // pmset's DarkWake: 2 s awake every 16 minutes of sleep
        asleep(Duration.ofMinutes(16));
        awake(Duration.ofSeconds(2));

        assertThat(downtime.awakeFor()).isLessThan(Downtime.MIN_AWAKE);
        assertThat(downtime.isAvailable()).isFalse();

        asleep(Duration.ofMinutes(16));
        // The ticker's check right after the real wake: the wake is dated when a check sees it
        assertThat(downtime.check()).isPresent();
        awake(Duration.ofSeconds(59));
        assertThat(downtime.isAvailable()).isFalse();

        awake(Duration.ofSeconds(1));
        assertThat(downtime.awakeFor()).isGreaterThanOrEqualTo(Downtime.MIN_AWAKE);
        assertThat(downtime.isAvailable()).isTrue();
    }

    @Test
    void aQuestionChecksTheClocksSoASleepNoTickSawStillCounts() {
        downtime.check();
        awake(Duration.ofMinutes(10));
        downtime.check();
        // No tick ran during the sleep or after the wake: awakeFor samples first
        asleep(Duration.ofHours(3));
        awake(Duration.ofSeconds(3));

        assertThat(downtime.awakeFor()).isEqualTo(Duration.ofSeconds(0));
        assertThat(downtime.sleptSoFar()).isEqualTo(Duration.ofHours(3));
    }

    @Test
    void aNetworkLossMakesTheMachineUnavailableUntilTheRetryOrTheNextWake() {
        downtime.check();
        downtime.networkLost("job 01J", "API Error: Connection error.");

        assertThat(downtime.networkDown()).isTrue();
        assertThat(downtime.isAvailable()).isFalse();
        assertThat(downtime.recent(5)).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo("NETWORK_LOST");
            assertThat(e.from()).isEqualTo(clock.instant());
            assertThat(e.to()).isEmpty();
            assertThat(e.detail()).isEqualTo("job 01J: API Error: Connection error.");
        });

        awake(Downtime.NETWORK_RETRY.minusSeconds(1));
        assertThat(downtime.networkDown()).isTrue();
        awake(Duration.ofSeconds(1));
        assertThat(downtime.networkDown()).isFalse();
        assertThat(downtime.isAvailable()).isTrue();

        downtime.networkLost("job 01K", "ENOTFOUND");
        assertThat(downtime.networkDown()).isTrue();
        asleep(Duration.ofMinutes(20));
        downtime.check();
        awake(Downtime.MIN_AWAKE);
        // A wake is a fresh chance: the loss before it no longer counts
        assertThat(downtime.networkDown()).isFalse();
        assertThat(downtime.isAvailable()).isTrue();
    }

    @Test
    void theMonotonicSourceIsTheOneGiven() {
        assertThat(downtime.nanos()).isEqualTo(nanos.get());
        awake(Duration.ofSeconds(1));
        assertThat(downtime.nanos()).isEqualTo(nanos.get());
    }

    @Test
    void withoutADatabaseNothingIsRecordedButSleepsAreStillFound() {
        Downtime inMemory = JobsModule.downtime(clock, nanos::get);
        inMemory.check();
        asleep(Duration.ofMinutes(5));
        assertThat(inMemory.check()).isPresent();
        assertThat(inMemory.recent(5)).isEmpty();
    }

    @Test
    void noneNeverSleepsAndIsAlwaysAvailable() {
        Downtime none = Downtime.none();
        assertThat(none.check()).isEmpty();
        assertThat(none.isAvailable()).isTrue();
        assertThat(none.awakeFor()).isGreaterThan(Duration.ofDays(1));
        assertThat(none.sleptSoFar()).isZero();
        none.networkLost("x", "y");
        assertThat(none.networkDown()).isFalse();
    }
}
