package dev.joao.skeptic.mcp.auth;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;

/**
 * What a bearer token authorises: a review job's {@link ReviewScope} or an ask job's {@link AskScope}, never both
 * (THR §2.3). A token is issued for one kind and resolves only to it, so a review token never reaches an ask tool and
 * an ask token never reaches a submission tool.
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
}
