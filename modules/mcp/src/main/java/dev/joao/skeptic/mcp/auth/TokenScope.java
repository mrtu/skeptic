package dev.joao.skeptic.mcp.auth;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.mcp.explain.ExplainScope;

/**
 * What a bearer token authorises: a review job's {@link ReviewScope}, an ask job's {@link AskScope} or an explain
 * job's {@link ExplainScope} (AI-9), one only (THR §2.3). A token is issued for one kind and resolves only to it, so a
 * review token never reaches an ask or explain tool, an ask token never reaches a submission tool, and an explain token
 * reaches its own tools alone.
 */
public sealed interface TokenScope {
    /** The job the token was issued for. */
    JobId job();

    /** A review job's token: the read, navigation and submission tools. */
    record Review(ReviewScope scope) implements TokenScope {
        @Override
        public JobId job() {
            return scope.job();
        }
    }

    /** An ask job's token: the read and navigation tools a review has, {@code thread_reply} and {@code propose_*}. */
    record Ask(AskScope scope) implements TokenScope {
        @Override
        public JobId job() {
            return scope.job();
        }
    }

    /** An explain job's token (AI-9): the read tools of {@code submit_explanation}'s {@code reads}, and it. */
    record Explain(ExplainScope scope) implements TokenScope {
        @Override
        public JobId job() {
            return scope.job();
        }
    }
}
