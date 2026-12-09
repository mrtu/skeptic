package dev.joao.skeptic.workflows.export;

import dev.joao.skeptic.jobs.JobContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/** An in-memory {@link JobContext} for driving a handler directly. */
final class StubContext implements JobContext {
    private final Map<String, Optional<String>> stages = new LinkedHashMap<>();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    /** What remains under the PR cap, as the queue reports it. */
    volatile BigDecimal budget = new BigDecimal("30");

    void cancel() {
        cancelled.set(true);
    }

    synchronized Map<String, Optional<String>> stages() {
        return Map.copyOf(stages);
    }

    @Override
    public synchronized void completeStage(String stage, Optional<String> payload) {
        stages.put(stage, payload);
    }

    @Override
    public synchronized Optional<String> resumeData(String stage) {
        return stages.getOrDefault(stage, Optional.empty());
    }

    @Override
    public synchronized boolean isStageComplete(String stage) {
        return stages.containsKey(stage);
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }

    @Override
    public Optional<BigDecimal> remainingBudget() {
        return Optional.of(budget);
    }

    @Override
    public void recordCost(BigDecimal cost, int tokensIn, int tokensOut, int turns, Duration duration) {}

    @Override
    public void setSessionId(String sessionId) {}

    @Override
    public void setModel(String model, String effort) {}

    @Override
    public void setCliInfo(String cliVersion, String skillHash) {}
}
