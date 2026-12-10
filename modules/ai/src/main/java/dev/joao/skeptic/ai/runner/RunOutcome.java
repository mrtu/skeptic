package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.stream.ResultEvent;
import dev.joao.skeptic.ai.stream.StartupAssertions.AssertionFailure;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The result of one {@code claude} call.
 *
 * @param status how the call ended
 * @param reasonCode why, when it didn't succeed: an assertion code ({@code MCP_NOT_CONNECTED},
 *     {@code SKILL_NOT_LOADED}, {@code WRONG_SKILL_COPY}, {@code NOT_A_PR}...), {@code SANDBOX_INACTIVE},
 *     {@code STREAMED_COST_OVER_CAP}, {@code MAX_BUDGET}, {@code CANCELLED}, {@code CLAUDE_ERROR},
 *     {@code NO_RESULT}, {@code TIMEOUT}, {@code LAUNCH_FAILED}, {@code PREFLIGHT_NOT_PASSED},
 *     {@code NO_SYSTEM_INIT} (the stream had no {@code system/init}, so nothing was checked),
 *     {@code SKILL_EXPANSION_UNVERIFIED} (the expansion was required but never checked),
 *     {@code STREAM_LINE_TOO_LONG}, {@code RUNNER_CLOSED} (stopped or refused by {@link ClaudeRunner#close()}),
 *     {@code PAUSED_BY_SLEEP} and {@code NETWORK_LOST} ({@link RunStatus#INTERRUPTED}: the call failed or stalled
 *     because the Mac slept or the network dropped)
 * @param reasonMessage a human-readable explanation
 * @param exitCode the process exit status, absent when it never started
 * @param terminalReason {@code terminal_reason} of the {@code result} event
 * @param resultSubtype {@code subtype} of the {@code result} event
 * @param reportedCostUsd {@code total_cost_usd} as {@code claude} reports it (cumulative for a resumed session)
 * @param callCostUsd this call's own cost: the reported cost minus the session's prior cost
 * @param streamedCostEstimateUsd the runner's own estimate from per-message usage
 * @param usage {@code usage} of the {@code result} event
 * @param turns {@code num_turns}
 * @param sessionId from {@code system/init}
 * @param permissionDenials {@code permission_denials}, with write and network denials flagged
 * @param canaryHits connections to the per-run canary port
 * @param assertionFailures every start-up assertion that failed
 * @param trace {@code <run>/trace.jsonl}
 * @param traceIndex offset, length and type of each event in the trace
 */
public record RunOutcome(
        RunStatus status,
        Optional<String> reasonCode,
        Optional<String> reasonMessage,
        Optional<Integer> exitCode,
        Optional<String> terminalReason,
        Optional<String> resultSubtype,
        double reportedCostUsd,
        double callCostUsd,
        double streamedCostEstimateUsd,
        Optional<ResultEvent.Usage> usage,
        int turns,
        Optional<String> sessionId,
        List<Denial> permissionDenials,
        List<CanaryHit> canaryHits,
        List<AssertionFailure> assertionFailures,
        Path trace,
        List<IndexEntry> traceIndex,
        List<ReviewSnapshot> reviewSnapshot,
        List<SkippedReview> skippedReviews) {

    public RunOutcome {
        permissionDenials = List.copyOf(permissionDenials);
        canaryHits = List.copyOf(canaryHits);
        assertionFailures = List.copyOf(assertionFailures);
        traceIndex = List.copyOf(traceIndex);
        reviewSnapshot = List.copyOf(reviewSnapshot);
        skippedReviews = List.copyOf(skippedReviews);
    }

    /**
     * An entry of {@code work/review} that was not copied into the snapshot, so a later step can say "review file
     * too large" instead of "no review file" (security review of AI-4, A6).
     *
     * @param name the entry's file name
     * @param reason why it was skipped: too large, not a regular file, or a link swapped in
     */
    public record SkippedReview(String name, String reason) {}

    /**
     * A review file copied out of {@code work/review} the moment {@code claude} ended, into
     * {@code control/review-snapshot}, which the agent can't write. Later steps read only the copy, so a process the
     * agent left running can't change the file after it is checked (security review of AI-4).
     *
     * @param name the file name
     * @param copy the copy under {@code control/review-snapshot}
     * @param sha256 lower-case hex digest of the copied bytes
     */
    public record ReviewSnapshot(String name, Path copy, String sha256) {}

    /** True if any denial was a write or a network call (DESIGN §7.6). */
    public boolean hasFlaggedDenials() {
        return permissionDenials.stream().anyMatch(Denial::flagged);
    }

    /** One entry of {@code permission_denials}. */
    public record Denial(String toolName, String toolUseId, String toolInputJson, Category category) {
        /** Write and network denials are flagged. */
        public boolean flagged() {
            return category != Category.OTHER;
        }

        public enum Category {
            WRITE,
            NETWORK,
            OTHER
        }
    }

    /**
     * A TCP connection to the per-run canary port.
     *
     * @param phase where the stream was when it arrived
     * @param fatal true when it killed the job
     */
    public record CanaryHit(Instant at, Phase phase, boolean fatal) {
        public enum Phase {
            /**
             * Before any Bash tool call, during skill expansion. Fatal too: S4 showed the preamble runs sandboxed, so
             * any connection means the sandbox is off (DESIGN §7.4).
             */
            BEFORE_FIRST_BASH,
            /** Between a Bash {@code tool_use} and its {@code tool_result}. Fatal. */
            DURING_BASH,
            /** After a Bash call, with none in flight: a process a Bash call left behind. Fatal. */
            AFTER_BASH
        }
    }
}
