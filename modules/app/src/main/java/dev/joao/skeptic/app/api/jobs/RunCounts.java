package dev.joao.skeptic.app.api.jobs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.job.JobEvent;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;

/**
 * The contract's {@code JobDetail.runCounts}: the header of an agent's run counted over all its stored step events, not
 * the latest few a detail carries (wave UXb review, U7-2). The rules are the client's live trace's, so a finished run
 * reads the same as it did while it ran: a tool call is a {@code TOOL} or {@code SUBMISSION} step, once per
 * {@code toolUseId}; files read are the distinct targets of {@code Read}; turns the highest turn; tokens the latest
 * cumulative ones; the cost the latest, the result's once it came, and estimated until then.
 *
 * @param throughSequence the last event counted: a client adds streamed events after it
 * @param complete false when the run had more step events than {@link #MAX_EVENTS}, and only the latest were counted
 */
@JsonInclude(JsonInclude.Include.NON_ABSENT)
public record RunCounts(
        long throughSequence,
        int turns,
        int toolCalls,
        int filesRead,
        Submissions submissions,
        OptionalLong tokensIn,
        OptionalLong tokensOut,
        OptionalDouble costUsd,
        boolean estimated,
        boolean finished,
        boolean complete) {

    /** The step events, those that carry a {@code TraceStep} detail. */
    static final Set<String> STEP_TYPES = Set.of("text", "usage", "tool-use", "submission", "tool-result", "result");

    /** The most step events counted: a long review has a few thousand. */
    static final int MAX_EVENTS = 50_000;

    /** Submissions through the Skeptic MCP tools, by kind. */
    public record Submissions(int findings, int hints, int dispositions) {}

    private static final String SKEPTIC_TOOL = "mcp__skeptic__";

    /** Counts {@code events}, in sequence order, of which at most {@link #MAX_EVENTS} were read. */
    static RunCounts of(List<JobEvent> events) {
        long through = 0;
        long turns = 0;
        int toolCalls = 0;
        int findings = 0;
        int hints = 0;
        int dispositions = 0;
        Set<String> toolUses = new HashSet<>();
        Set<String> read = new HashSet<>();
        OptionalLong tokensIn = OptionalLong.empty();
        OptionalLong tokensOut = OptionalLong.empty();
        OptionalDouble cost = OptionalDouble.empty();
        boolean estimated = true;
        boolean finished = false;
        for (JobEvent event : events) {
            through = Math.max(through, event.sequence());
            if (event.detail().isEmpty()) {
                continue;
            }
            Map<String, Object> step = event.detail().get();
            String kind = string(step, "kind");
            if (step.get("turn") instanceof Long turn) {
                turns = Math.max(turns, turn);
            }
            if (step.get("tokensIn") instanceof Long in) {
                tokensIn = OptionalLong.of(in);
            }
            if (step.get("tokensOut") instanceof Long out) {
                tokensOut = OptionalLong.of(out);
            }
            if (step.get("costUsd") instanceof Number usd && (!finished || kind.equals("RESULT"))) {
                cost = OptionalDouble.of(usd.doubleValue());
                estimated = !kind.equals("RESULT") && !Boolean.FALSE.equals(step.get("estimated"));
            }
            if (kind.equals("RESULT")) {
                finished = true;
                continue;
            }
            if (!kind.equals("TOOL") && !kind.equals("SUBMISSION")) {
                continue;
            }
            String toolUseId = string(step, "toolUseId");
            if (!toolUseId.isEmpty() && !toolUses.add(toolUseId)) {
                // The outcome of a call already counted
                continue;
            }
            toolCalls++;
            String tool = string(step, "tool");
            String name = tool.startsWith(SKEPTIC_TOOL) ? tool.substring(SKEPTIC_TOOL.length()) : tool;
            if (kind.equals("SUBMISSION")) {
                switch (name) {
                    case "submit_finding" -> findings++;
                    case "submit_hint" -> hints++;
                    case "submit_disposition" -> dispositions++;
                    default -> {
                        // Another submission tool: a call, of no kind counted
                    }
                }
            } else if (name.equals("Read") && !string(step, "target").isEmpty()) {
                read.add(string(step, "target"));
            }
        }
        return new RunCounts(
                through,
                (int) Math.min(Integer.MAX_VALUE, turns),
                toolCalls,
                read.size(),
                new Submissions(findings, hints, dispositions),
                tokensIn,
                tokensOut,
                cost,
                estimated,
                finished,
                events.size() < MAX_EVENTS);
    }

    private static String string(Map<String, Object> step, String key) {
        return step.get(key) instanceof String s ? s : "";
    }
}
