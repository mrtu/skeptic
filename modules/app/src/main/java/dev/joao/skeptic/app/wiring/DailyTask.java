package dev.joao.skeptic.app.wiring;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.SmartLifecycle;

/**
 * Runs a task on a fixed period while the context runs, on a thread of its own. A run that fails is logged and the
 * next one still comes, which a bare {@code scheduleAtFixedRate} would not do. A paused test context stops it, and a
 * restarted one schedules it again.
 */
@Slf4j
final class DailyTask implements SmartLifecycle {
    private final String name;
    private final Callable<?> task;
    private final Duration initialDelay;
    private final Duration period;
    private @Nullable ScheduledExecutorService executor;
    private @Nullable ScheduledFuture<?> scheduled;

    /**
     * @param name the thread's name and the log's
     * @param initialDelay before the first run, after the context starts
     * @param period between the starts of two runs
     */
    DailyTask(String name, Callable<?> task, Duration initialDelay, Duration period) {
        this.name = name;
        this.task = task;
        this.initialDelay = initialDelay;
        this.period = period;
    }

    /** Between the starts of two runs. */
    Duration period() {
        return period;
    }

    @Override
    public synchronized void start() {
        if (scheduled != null) {
            return;
        }
        ScheduledExecutorService started = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name(name).daemon().factory());
        executor = started;
        scheduled = started.scheduleAtFixedRate(
                this::runOnce, initialDelay.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void runOnce() {
        try {
            Object result = task.call();
            log.info("{} ran: {}", name, result);
        } catch (Exception e) {
            log.warn("{} failed, it runs again in {}", name, period, e);
        }
    }

    @Override
    public synchronized void stop() {
        ScheduledExecutorService running = executor;
        if (running != null) {
            running.shutdownNow();
        }
        executor = null;
        scheduled = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return scheduled != null;
    }
}
