package dev.joao.skeptic.mcp.explain;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What an {@code EXPLAIN} job may read and explain (AI-9): one PR, the commits the job pinned, and the symbols of each
 * story of the plan it pinned. The MCP layer derives it from the job's bearer token, so no explain tool takes a PR or
 * commit argument, and a token resolves to one kind of scope only.
 *
 * @param job the {@code EXPLAIN} job
 * @param pr the PR
 * @param base the merge-base of {@code head}
 * @param head the PR head the job pinned
 * @param stories each story's id ({@code S1}, {@code S2}) with the symbol ids of its tree, the only keys a summary and
 *     a note may have
 */
public record ExplainScope(JobId job, PrNumber pr, CommitSha base, CommitSha head, Map<String, Set<String>> stories) {
    /** What a story id looks like: the plan writes {@code S<position>}. */
    public static final Pattern STORY_ID = Pattern.compile("S[1-9][0-9]{0,3}");

    public ExplainScope {
        Map<String, Set<String>> copy = new LinkedHashMap<>();
        stories.forEach((id, symbols) -> {
            if (!STORY_ID.matcher(id).matches()) {
                throw new IllegalArgumentException("not a story id: " + id);
            }
            copy.put(id, Set.copyOf(symbols));
        });
        stories = java.util.Collections.unmodifiableMap(copy);
    }

    /** The story ids in plan order. */
    public List<String> storyIds() {
        return List.copyOf(stories.keySet());
    }

    /**
     * The same PR and commits as a {@link ReviewScope} with no previous ids, for the read tools an explanation shares
     * with a review. Never a scope to submit with: an explain token reaches no {@code submit_*} tool but its own.
     */
    public ReviewScope readScope() {
        return new ReviewScope(job, pr, base, head, Set.of());
    }
}
