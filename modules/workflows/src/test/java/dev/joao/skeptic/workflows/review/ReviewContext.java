package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.jobs.JobContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/** An in-memory {@link JobContext} that records what the review handler reports. */
final class ReviewContext implements JobContext {
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean outcomeReached = new AtomicBoolean();
    private final AtomicBoolean shuttingDown = new AtomicBoolean();
    private final Optional<BigDecimal> remaining;
    private final List<String> stages = new ArrayList<>();
    private volatile Optional<BigDecimal> cost = Optional.empty();
    private volatile int tokensIn;
    private volatile int tokensOut;
    private volatile int turns;
    private volatile Optional<String> session = Optional.empty();
    private volatile Optional<String> model = Optional.empty();
    private volatile Optional<String> cliVersion = Optional.empty();
    private volatile Optional<String> skillHash = Optional.empty();
    private final java.util.Map<String, StageHook> hooks = new java.util.concurrent.ConcurrentHashMap<>();

    /** Runs when the handler reports a stage complete, before it goes on: a test's way into the gap between stages. */
    @FunctionalInterface
    interface StageHook {
        void run() throws Exception;
    }

    /** {@code hook} runs when {@code stage} completes. */
    ReviewContext after(String stage, StageHook hook) {
        hooks.put(stage, hook);
        return this;
    }

    ReviewContext(BigDecimal remaining) {
        this.remaining = Optional.of(remaining);
    }

    ReviewContext() {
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

    @Override
    public boolean isShuttingDown() {
        return shuttingDown.get();
    }

    @Override
    public void outcomeReached() {
        outcomeReached.set(true);
    }

    /** Whether the handler said the job reached an outcome of its own. */
    boolean hasReachedOutcome() {
        return outcomeReached.get();
    }

    synchronized List<String> stages() {
        return List.copyOf(stages);
    }

    Optional<BigDecimal> cost() {
        return cost;
    }

    int tokensIn() {
        return tokensIn;
    }

    int tokensOut() {
        return tokensOut;
    }

    int turns() {
        return turns;
    }

    Optional<String> session() {
        return session;
    }

    Optional<String> model() {
        return model;
    }

    Optional<String> cliVersion() {
        return cliVersion;
    }

    Optional<String> skillHash() {
        return skillHash;
    }

    @Override
    public void completeStage(String stage, Optional<String> payload) {
        synchronized (this) {
            stages.add(stage);
        }
        StageHook hook = hooks.get(stage);
        if (hook != null) {
            try {
                hook.run();
            } catch (Exception e) {
                throw new IllegalStateException("the test's hook after " + stage + " failed", e);
            }
        }
    }

    @Override
    public synchronized Optional<String> resumeData(String stage) {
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
    public Optional<BigDecimal> remainingBudget() {
        return remaining;
    }

    @Override
    public void recordCost(BigDecimal cost, int tokensIn, int tokensOut, int turns, Duration duration) {
        this.cost = Optional.of(cost);
        this.tokensIn = tokensIn;
        this.tokensOut = tokensOut;
        this.turns = turns;
    }

    @Override
    public void setSessionId(String sessionId) {
        this.session = Optional.of(sessionId);
    }

    @Override
    public void setModel(String model, String effort) {
        this.model = Optional.of(model + "/" + effort);
    }

    @Override
    public void setCliInfo(String cliVersion, String skillHash) {
        this.cliVersion = Optional.of(cliVersion);
        this.skillHash = Optional.of(skillHash);
    }
}
