package dev.joao.skeptic.workflows.internal.trace;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * The contract's {@code TraceStep}: one step of a running agent, sent as a job event's {@code detail}. Strings are
 * cleaned and cut by {@link TraceSteps} before they get here.
 *
 * @param turn the agent's turn, from 1, in this call of {@code claude}
 * @param toolUseId the stream's {@code tool_use} id, linking a step to its later outcome
 * @param tokensIn cumulative input tokens, cache reads and writes included
 * @param tokensOut cumulative output tokens
 * @param costUsd cumulative cost, estimated from {@link TracePrices} while {@code estimated}
 */
public record TraceStep(
        int turn,
        Kind kind,
        Optional<String> toolUseId,
        Optional<String> tool,
        Optional<String> target,
        Optional<String> findingId,
        Optional<Outcome> outcome,
        OptionalLong tokensIn,
        OptionalLong tokensOut,
        OptionalDouble costUsd,
        Optional<Boolean> estimated) {

    /** The contract's {@code TraceStep.kind}. */
    public enum Kind {
        TOOL,
        SUBMISSION,
        TEXT,
        USAGE,
        RESULT
    }

    /** The contract's {@code TraceStep.outcome}. */
    public enum Outcome {
        OK,
        ERROR,
        DENIED
    }

    static TraceStep of(int turn, Kind kind) {
        return new TraceStep(
                turn,
                kind,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                OptionalLong.empty(),
                OptionalLong.empty(),
                OptionalDouble.empty(),
                Optional.empty());
    }

    TraceStep withToolUseId(String toolUseId) {
        return new TraceStep(
                turn,
                kind,
                Optional.of(toolUseId).filter(s -> !s.isEmpty()),
                tool,
                target,
                findingId,
                outcome,
                tokensIn,
                tokensOut,
                costUsd,
                estimated);
    }

    TraceStep withTool(String toolUseId, String tool) {
        return new TraceStep(
                turn,
                kind,
                Optional.of(toolUseId).filter(s -> !s.isEmpty()),
                Optional.of(tool),
                target,
                findingId,
                outcome,
                tokensIn,
                tokensOut,
                costUsd,
                estimated);
    }

    TraceStep withTarget(Optional<String> target, Optional<String> findingId) {
        return new TraceStep(
                turn, kind, toolUseId, tool, target, findingId, outcome, tokensIn, tokensOut, costUsd, estimated);
    }

    TraceStep withOutcome(Outcome outcome) {
        return new TraceStep(
                turn,
                kind,
                toolUseId,
                tool,
                target,
                findingId,
                Optional.of(outcome),
                tokensIn,
                tokensOut,
                costUsd,
                estimated);
    }

    TraceStep withUsage(long tokensIn, long tokensOut, OptionalDouble costUsd, boolean estimated) {
        return new TraceStep(
                turn,
                kind,
                toolUseId,
                tool,
                target,
                findingId,
                outcome,
                OptionalLong.of(tokensIn),
                OptionalLong.of(tokensOut),
                costUsd,
                costUsd.isPresent() ? Optional.of(estimated) : Optional.empty());
    }

    /** As a job event's detail: the contract's field names, absent fields left out. */
    public Map<String, Object> toDetail() {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("turn", (long) turn);
        detail.put("kind", kind.name());
        toolUseId.ifPresent(v -> detail.put("toolUseId", v));
        tool.ifPresent(v -> detail.put("tool", v));
        target.ifPresent(v -> detail.put("target", v));
        findingId.ifPresent(v -> detail.put("findingId", v));
        outcome.ifPresent(v -> detail.put("outcome", v.name()));
        tokensIn.ifPresent(v -> detail.put("tokensIn", v));
        tokensOut.ifPresent(v -> detail.put("tokensOut", v));
        costUsd.ifPresent(v -> detail.put("costUsd", v));
        estimated.ifPresent(v -> detail.put("estimated", v));
        return detail;
    }
}
