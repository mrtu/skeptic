package dev.joao.skeptic.workflows.carry;

import dev.joao.skeptic.jobs.JobContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** An in-memory {@link JobContext} that counts every cost or model the handler reports, which must be none. */
final class CarryContext implements JobContext {
    private final Map<String, Optional<String>> stages = new LinkedHashMap<>();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    final AtomicInteger aiReports = new AtomicInteger();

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
        return Optional.empty();
    }

    @Override
    public void recordCost(BigDecimal cost, int tokensIn, int tokensOut, int turns, Duration duration) {
        aiReports.incrementAndGet();
    }

    @Override
    public void setSessionId(String sessionId) {
        aiReports.incrementAndGet();
    }

    @Override
    public void setModel(String model, String effort) {
        aiReports.incrementAndGet();
    }

    @Override
    public void setCliInfo(String cliVersion, String skillHash) {
        aiReports.incrementAndGet();
    }
}
