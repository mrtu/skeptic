package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.workflows.internal.explain.SqliteExplainHints;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * The review's hints an explanation places on its stories (AI-9): the {@code submit_hint} hints of the PR's reviews at
 * the pinned head, placed on a story by the unit they name. Untrusted text.
 */
public interface ExplainHints {
    /** The active hints the PR's reviews of {@code head} submitted, oldest first. */
    List<Hint> of(PrNumber pr, CommitSha head);

    /** No hints. */
    static ExplainHints none() {
        return (pr, head) -> List.of();
    }

    /**
     * The hints in {@code skeptic.db}: the findings module's {@code hint} table joined to the jobs' {@code job} table
     * by the review job that submitted them. Read-only.
     */
    static ExplainHints sqlite(DataSource dataSource) {
        return new SqliteExplainHints(dataSource);
    }

    /**
     * One hint.
     *
     * @param kind {@code INTENT}, {@code RISK}, {@code QUESTION}, {@code USE_CASE}, {@code TEST_GAP} or {@code FIX}
     * @param unit the review unit it names, when it names one
     * @param text the agent's text. Untrusted
     */
    record Hint(String kind, Optional<String> unit, String text) {}
}
