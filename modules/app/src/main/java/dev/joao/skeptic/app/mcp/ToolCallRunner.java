package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.mcp.read.ToolResult;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

/**
 * Runs tool calls with a timeout and a cap on how many run at once. Whatever goes wrong becomes a tool error the
 * agent can read, never an exception or a stack trace.
 *
 * <p>A call that times out is interrupted. It keeps its slot until it actually returns, so handlers that ignore the
 * interrupt can't pile up beyond {@code maxConcurrentCalls}.
 */
@Slf4j
public final class ToolCallRunner implements AutoCloseable {

    static final String TIMEOUT = "timeout";
    static final String BUSY = "busy";
    static final String INTERNAL = "internal_error";

    private final Duration timeout;
    private final Semaphore slots;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ToolCallRunner(Duration timeout, int maxConcurrentCalls) {
        this.timeout = timeout;
        this.slots = new Semaphore(maxConcurrentCalls);
    }

    /**
     * Runs {@code call} on its own thread and waits at most the timeout.
     *
     * @param tool the registered tool name, for the log
     */
    public ToolResult run(String tool, Supplier<ToolResult> call) {
        if (!slots.tryAcquire()) {
            return ToolResult.error(BUSY, "Too many tool calls are running. Try again shortly.");
        }
        var mdc = MDC.getCopyOfContextMap();
        // Claimed by whichever comes first: the task starting, or a cancel before it started. The claimant releases.
        AtomicBoolean claimed = new AtomicBoolean();
        Future<ToolResult> future;
        try {
            future = executor.submit(() -> {
                if (!claimed.compareAndSet(false, true)) {
                    return internalError();
                }
                if (mdc != null) {
                    MDC.setContextMap(mdc);
                }
                try {
                    return call.get();
                } finally {
                    MDC.clear();
                    slots.release();
                }
            });
        } catch (RuntimeException e) {
            release(claimed);
            log.warn("Tool {} could not start", tool, e);
            return internalError();
        }
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            release(claimed);
            log.warn("Tool {} timed out after {}", tool, timeout);
            return ToolResult.error(TIMEOUT, "The tool did not finish within " + timeout.toMillis() + " ms.");
        } catch (ExecutionException e) {
            log.warn("Tool {} failed", tool, e.getCause());
            return internalError();
        } catch (InterruptedException e) {
            future.cancel(true);
            release(claimed);
            Thread.currentThread().interrupt();
            return internalError();
        }
    }

    /** Releases the slot of a task that never started. A started task releases its own slot when it returns. */
    private void release(AtomicBoolean claimed) {
        if (claimed.compareAndSet(false, true)) {
            slots.release();
        }
    }

    private static ToolResult internalError() {
        return ToolResult.error(INTERNAL, "The tool failed. Skeptic logged the cause.");
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
