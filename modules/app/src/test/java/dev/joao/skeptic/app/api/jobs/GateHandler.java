package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import tools.jackson.databind.json.JsonMapper;

/**
 * A deterministic handler that tests hold open. Per PR (from the params' {@code pr}): it completes stage
 * {@code first}, emits {@code gate-waiting}, waits until the test opens the gate or the job is cancelled, then
 * completes {@code second}. Stage {@code third} is declared but never recorded.
 */
public final class GateHandler implements JobHandler {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JobEvents events;
    private final Map<Integer, CountDownLatch> gates = new ConcurrentHashMap<>();
    private final List<Integer> started = new CopyOnWriteArrayList<>();
    private final Set<Integer> sawCancel = ConcurrentHashMap.newKeySet();
    private final Set<Integer> failing = ConcurrentHashMap.newKeySet();
    private volatile boolean allOpen;

    public GateHandler(JobEvents events) {
        this.events = events;
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        int pr = JSON.readTree(params).get("pr").asInt();
        started.add(pr);
        context.completeStage("first");
        events.emit(job, "gate-waiting", "Waiting for the test to open gate " + pr);
        CountDownLatch gate = gate(pr);
        while (!gate.await(10, TimeUnit.MILLISECONDS)) {
            if (context.isCancelled()) {
                sawCancel.add(pr);
                return;
            }
        }
        if (failing.contains(pr)) {
            throw new IllegalStateException("gate " + pr + " failed");
        }
        context.completeStage("second");
    }

    @Override
    public boolean isDeterministic() {
        return true;
    }

    @Override
    public List<String> stages() {
        return List.of("first", "second", "third");
    }

    public void open(int pr) {
        gate(pr).countDown();
    }

    /** Closes the PR's gate again, for the next job of that PR. */
    public void reclose(int pr) {
        gates.put(pr, new CountDownLatch(1));
    }

    public void failOnOpen(int pr) {
        failing.add(pr);
    }

    /** Opens every gate, including those of jobs that start later, until {@link #closeNewGates()}. */
    public void openAll() {
        allOpen = true;
        gates.values().forEach(CountDownLatch::countDown);
    }

    public void closeNewGates() {
        allOpen = false;
    }

    public boolean started(int pr) {
        return started.contains(pr);
    }

    public boolean sawCancel(int pr) {
        return sawCancel.contains(pr);
    }

    private CountDownLatch gate(int pr) {
        return gates.computeIfAbsent(pr, k -> new CountDownLatch(allOpen ? 0 : 1));
    }

    /** Polls a condition for up to five seconds. */
    public static void await(String what, BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(5));
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("timed out waiting for " + what);
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
