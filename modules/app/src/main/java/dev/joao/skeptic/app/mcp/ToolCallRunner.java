package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.mcp.read.ToolResult;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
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
 * Runs tool calls with a timeout, a cap on how many run at once, and a share of that cap per token. Whatever goes
 * wrong becomes a tool error the agent can read, never an exception or a stack trace.
 *
 * <p>A call that times out is interrupted. It keeps its slots until it actually returns, so handlers that ignore the
 * interrupt can't pile up beyond {@code maxConcurrentCalls}, and one token's slow calls can't take more than its
 * share: other tokens keep the rest. The agent is told that a timed-out call may still complete.
 *
 * <p>A token's share is counted only while it has calls running: the count goes when its last call returns, so a
 * job whose token was revoked, or that ended, leaves nothing behind (F5-6).
 */
@Slf4j
public final class ToolCallRunner implements AutoCloseable {

    static final String TIMEOUT = "timeout";
    static final String BUSY = "busy";
    static final String INTERNAL = "internal_error";

    private final Duration timeout;
    private final Semaphore slots;
    private final int perToken;
    /** Calls running per token. A token with none has no entry. */
    private final ConcurrentHashMap<String, Integer> tokenCalls = new ConcurrentHashMap<>();

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ToolCallRunner(Duration timeout, int maxConcurrentCalls) {
        this(timeout, maxConcurrentCalls, maxConcurrentCalls);
    }

    /**
     * @param maxConcurrentCalls calls running at once across all tokens
     * @param maxCallsPerToken calls one token may have running at once, at most {@code maxConcurrentCalls}
     */
    public ToolCallRunner(Duration timeout, int maxConcurrentCalls, int maxCallsPerToken) {
        if (maxCallsPerToken < 1 || maxCallsPerToken > maxConcurrentCalls) {
            throw new IllegalArgumentException("maxCallsPerToken must be between 1 and maxConcurrentCalls");
        }
        this.timeout = timeout;
        this.slots = new Semaphore(maxConcurrentCalls);
        this.perToken = maxCallsPerToken;
    }

    /**
     * Runs {@code call} on its own thread and waits at most the timeout.
     *
     * @param token whose share the call counts against, the job of the bearer token
     * @param tool the registered tool name, for the log
     */
    public ToolResult run(String token, String tool, Supplier<ToolResult> call) {
        if (!acquireShare(token)) {
            return ToolResult.error(BUSY, "This job has too many tool calls running. Wait for one to return.");
        }
        if (!slots.tryAcquire()) {
            releaseShare(token);
            return ToolResult.error(BUSY, "Too many tool calls are running. Try again shortly.");
        }
        Runnable releaseSlots = () -> {
            slots.release();
            releaseShare(token);
        };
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
                    releaseSlots.run();
                }
            });
        } catch (RuntimeException e) {
            release(claimed, releaseSlots);
            log.warn("Tool {} could not start", tool, e);
            return internalError();
        }
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            release(claimed, releaseSlots);
            log.warn("Tool {} timed out after {}", tool, timeout);
            return ToolResult.error(
                    TIMEOUT,
                    "The tool did not finish within " + timeout.toMillis() + " ms. It may still complete: a submission"
                            + " may have been stored, and submitting the same id again replaces it.");
        } catch (ExecutionException e) {
            log.warn("Tool {} failed", tool, e.getCause());
            return internalError();
        } catch (InterruptedException e) {
            future.cancel(true);
            release(claimed, releaseSlots);
            Thread.currentThread().interrupt();
            return internalError();
        }
    }

    /** Counts a call against the token's share, false when the share is used up. */
    private boolean acquireShare(String token) {
        boolean[] acquired = {false};
        tokenCalls.compute(token, (t, running) -> {
            int now = running == null ? 0 : running;
            if (now >= perToken) {
                return running;
            }
            acquired[0] = true;
            return now + 1;
        });
        return acquired[0];
    }

    /** Gives a call's share back. The token's entry goes with its last running call. */
    private void releaseShare(String token) {
        tokenCalls.computeIfPresent(token, (t, running) -> running <= 1 ? null : running - 1);
    }

    /** The tokens with calls running, for tests. */
    int tokensWithCallsRunning() {
        return tokenCalls.size();
    }

    /** Releases the slots of a task that never started. A started task releases its own slots when it returns. */
    private static void release(AtomicBoolean claimed, Runnable releaseSlots) {
        if (claimed.compareAndSet(false, true)) {
            releaseSlots.run();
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
