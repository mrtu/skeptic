package dev.joao.skeptic.app.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.mcp.read.ToolResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The per-token share of the tool call slots and the timeout message (review of wave 2b, P1). Calls are held with
 * latches, never timed.
 */
class ToolCallRunnerTest {
    private final ToolCallRunner runner = new ToolCallRunner(Duration.ofMinutes(5), 4, 2);
    private final CountDownLatch release = new CountDownLatch(1);
    private final List<CompletableFuture<ToolResult>> held = new ArrayList<>();

    @AfterEach
    void stop() throws Exception {
        release.countDown();
        for (CompletableFuture<ToolResult> call : held) {
            call.get(10, TimeUnit.SECONDS);
        }
        runner.close();
    }

    @Test
    void oneTokensSlowCallsLeaveTheOtherSlotsToOtherTokens() throws Exception {
        hold("job-a");
        hold("job-a");

        assertThat(runner.run("job-a", "grep", ok()).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo(ToolCallRunner.BUSY));
        assertThat(runner.run("job-b", "grep", ok()).error()).isEmpty();
    }

    @Test
    void theGlobalCapStillHolds() throws Exception {
        hold("job-a");
        hold("job-a");
        hold("job-b");
        hold("job-b");

        assertThat(runner.run("job-c", "grep", ok()).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo(ToolCallRunner.BUSY));
    }

    @Test
    void aTokenGetsItsShareBackWhenItsCallsReturn() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch mayReturn = new CountDownLatch(1);
        CompletableFuture<ToolResult> call = CompletableFuture.supplyAsync(() -> runner.run("job-a", "grep", () -> {
            entered.countDown();
            await(mayReturn);
            return success();
        }));
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        hold("job-a");
        assertThat(runner.run("job-a", "grep", ok()).error()).isPresent();

        mayReturn.countDown();
        assertThat(call.get(10, TimeUnit.SECONDS).error()).isEmpty();

        assertThat(runner.run("job-a", "grep", ok()).error()).isEmpty();
    }

    /** F5-6: a job's share is counted only while it has calls running, so ended jobs leave nothing behind. */
    @Test
    void aTokensShareGoesWithItsLastCall() throws Exception {
        for (int job = 0; job < 20; job++) {
            assertThat(runner.run("job-" + job, "grep", ok()).error()).isEmpty();
        }
        assertThat(runner.tokensWithCallsRunning()).isZero();

        hold("job-a");
        hold("job-a");
        hold("job-b");
        assertThat(runner.tokensWithCallsRunning()).isEqualTo(2);
        hold("job-b");
        // Refused on the global cap: job-c's share is given back at once
        assertThat(runner.run("job-c", "grep", ok()).error()).isPresent();
        assertThat(runner.tokensWithCallsRunning()).isEqualTo(2);

        release.countDown();
        for (CompletableFuture<ToolResult> call : held) {
            call.get(10, TimeUnit.SECONDS);
        }
        assertThat(runner.tokensWithCallsRunning()).isZero();
        assertThat(runner.run("job-a", "grep", ok()).error()).isEmpty();
    }

    @Test
    void aTimedOutCallKeepsItsShareUntilItReturns() throws Exception {
        // Long enough for the call to start, so it is the call that times out and not its start
        ToolCallRunner quick = new ToolCallRunner(Duration.ofSeconds(1), 2, 1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        try {
            ToolResult timedOut = quick.run("job-a", "grep", () -> {
                entered.countDown();
                // A handler that ignores the interrupt
                awaitIgnoringInterrupts(release);
                returned.countDown();
                return success();
            });
            assertThat(timedOut.error())
                    .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo(ToolCallRunner.TIMEOUT));
            assertThat(entered.getCount()).as("the call started").isZero();
            assertThat(quick.tokensWithCallsRunning()).isOne();
            assertThat(quick.run("job-a", "grep", ok()).error())
                    .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo(ToolCallRunner.BUSY));

            release.countDown();
            assertThat(returned.await(10, TimeUnit.SECONDS)).isTrue();
            long failAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (quick.tokensWithCallsRunning() != 0 && System.nanoTime() < failAfter) {
                Thread.onSpinWait();
            }
            assertThat(quick.tokensWithCallsRunning()).isZero();
        } finally {
            release.countDown();
            quick.close();
        }
    }

    @Test
    void aTimedOutCallSaysItMayStillComplete() {
        ToolCallRunner quick = new ToolCallRunner(Duration.ofMillis(1), 1, 1);
        try {
            ToolResult result = quick.run("job-a", "submit_finding", () -> {
                await(release);
                return success();
            });

            assertThat(result.error()).hasValueSatisfying(e -> {
                assertThat(e.code()).isEqualTo(ToolCallRunner.TIMEOUT);
                assertThat(e.message()).contains("may still complete");
            });
        } finally {
            release.countDown();
            quick.close();
        }
    }

    @Test
    void theShareCannotExceedTheCap() {
        assertThatThrownBy(() -> new ToolCallRunner(Duration.ofSeconds(1), 2, 3))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ToolCallRunner(Duration.ofSeconds(1), 2, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Starts a call for the token that runs until the test ends, and waits until it holds its slots. */
    private void hold(String token) throws InterruptedException {
        CountDownLatch entered = new CountDownLatch(1);
        held.add(CompletableFuture.supplyAsync(() -> runner.run(token, "grep", () -> {
            entered.countDown();
            await(release);
            return success();
        })));
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
    }

    private static java.util.function.Supplier<ToolResult> ok() {
        return ToolCallRunnerTest::success;
    }

    private static ToolResult success() {
        return ToolResult.success(JsonMapper.builder().build().createObjectNode());
    }

    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
