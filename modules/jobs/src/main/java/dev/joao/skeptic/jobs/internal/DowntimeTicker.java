package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.jobs.Downtime;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Checks a {@link Downtime} every {@code period} of monotonic time on a daemon thread of its own, so a wake is dated
 * within a period of it. The scheduler's delay is monotonic: it does not fire while the Mac sleeps, and fires soon after
 * a wake. Closing stops it.
 */
public final class DowntimeTicker implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(DowntimeTicker.class);

    private final ScheduledExecutorService executor;

    public DowntimeTicker(Downtime downtime, Duration period) {
        this.executor = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("downtime").daemon().factory());
        @SuppressWarnings("unused")
        var scheduled = executor.scheduleWithFixedDelay(
                () -> {
                    try {
                        downtime.check();
                    } catch (RuntimeException e) {
                        log.warn("The down-time check failed", e);
                    }
                },
                0,
                period.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
