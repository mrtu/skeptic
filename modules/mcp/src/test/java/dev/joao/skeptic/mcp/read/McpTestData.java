package dev.joao.skeptic.mcp.read;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.core.testing.MutableClock;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Helper for creating test data in MCP handler tests. */
final class McpTestData {
    private McpTestData() {}

    static ReviewScope scope(PrNumber pr, CommitSha base, CommitSha head) {
        return new ReviewScope(JobId.of("01JDTEST00000000000000000A"), pr, base, head, Set.of());
    }

    static PrContext prContext(
            PrNumber pr,
            String title,
            String author,
            String body,
            String baseRef,
            CommitSha mergeBase,
            List<CiCheck> checks,
            List<ReviewThread> threads) {
        return new PrContext(
                pr, title, author, body, "open", baseRef, mergeBase, List.of(), List.of(), checks, threads);
    }

    static PrSnapshot prSnapshot(
            PrNumber pr,
            String title,
            String author,
            String url,
            String baseRef,
            CommitSha base,
            CommitSha head,
            CommitSha mergeBase,
            PrContext context) {
        // PrSnapshot's order is head, merge-base, base tip
        return new PrSnapshot(
                pr, title, author, url, baseRef, head, mergeBase, base, new MutableClock().instant(), context);
    }

    static CiCheck ciCheck(String name, String status) {
        return new CiCheck(name, status, List.of(), List.of());
    }

    static CiCheck ciCheckWithLog(String name, String status, List<String> logExcerpts) {
        return new CiCheck(name, status, List.of(), logExcerpts);
    }

    static ReviewThread thread(String id, String path, int line, List<ThreadComment> comments) {
        return new ReviewThread(id, Optional.of(RepoPath.of(path)), Optional.of(line), false, comments);
    }

    static ThreadComment comment(String author, String body) {
        return new ThreadComment(author, body, new MutableClock().instant());
    }
}
