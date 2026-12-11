package dev.joao.skeptic.workflows.ask;

import dev.joao.skeptic.jobs.JobContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/** An in-memory {@link JobContext} that records what the ask handler reports. */
final class TestAskContext implements JobContext {
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean shuttingDown = new AtomicBoolean();
    private final AtomicBoolean outcomeReached = new AtomicBoolean();
    private final Optional<BigDecimal> remaining;
    private final List<String> stages = new ArrayList<>();
    private volatile Optional<BigDecimal> cost = Optional.empty();
    private volatile Optional<String> session = Optional.empty();
    private volatile Optional<String> model = Optional.empty();

    TestAskContext(BigDecimal remaining) {
        this.remaining = Optional.of(remaining);
    }

    TestAskContext() {
        this(new BigDecimal("30"));
    }

    void cancel() {
        cancelled.set(true);
    }

    /** What {@code JobQueue.close} does: the shutdown flag, then the cancel. */
    void shutDown() {
        shuttingDown.set(true);
        cancelled.set(true);
    }

    boolean hasReachedOutcome() {
        return outcomeReached.get();
    }

    synchronized List<String> stages() {
        return List.copyOf(stages);
    }

    Optional<BigDecimal> cost() {
        return cost;
    }

    Optional<String> session() {
        return session;
    }

    Optional<String> model() {
        return model;
    }

    @Override
    public synchronized void completeStage(String stage, Optional<String> payload) {
        stages.add(stage);
    }

    @Override
    public Optional<String> resumeData(String stage) {
        return Optional.empty();
    }

    @Override
    public synchronized boolean isStageComplete(String stage) {
        return stages.contains(stage);
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }

    @Override
    public boolean isShuttingDown() {
        return shuttingDown.get();
    }

    @Override
    public void outcomeReached() {
        outcomeReached.set(true);
    }

    @Override
    public Optional<BigDecimal> remainingBudget() {
        return remaining;
    }

    @Override
    public void recordCost(BigDecimal cost, int tokensIn, int tokensOut, int turns, Duration duration) {
        this.cost = Optional.of(cost);
    }

    @Override
    public void setSessionId(String sessionId) {
        this.session = Optional.of(sessionId);
    }

    @Override
    public void setModel(String model, String effort) {
        this.model = Optional.of(model + " " + effort);
    }

    @Override
    public void setCliInfo(String cliVersion, String skillHash) {}
}
