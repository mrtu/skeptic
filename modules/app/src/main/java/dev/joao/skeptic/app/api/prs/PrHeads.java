package dev.joao.skeptic.app.api.prs;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Resolves the {@code {n}} and {@code ?head=} of the PR workspace endpoints to a synced snapshot, and knows which
 * commits a PR pinned. Anything not synced is a 404 problem, so a request can only reach commits sync recorded.
 */
@Component
public class PrHeads {

    private final PrSnapshots snapshots;

    /** Commits known to be pinned. Snapshots are only ever added, so the set only grows. */
    private final Set<CommitSha> pinned = ConcurrentHashMap.newKeySet();

    public PrHeads(PrSnapshots snapshots) {
        this.snapshots = snapshots;
    }

    /** A positive PR number, or empty for anything else. */
    public static Optional<PrNumber> number(String n) {
        try {
            int value = Integer.parseInt(n);
            return value >= 1 ? Optional.of(PrNumber.of(value)) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** The PR, if it was ever synced. */
    public PrNumber pr(String n) {
        PrNumber pr = number(n).orElseThrow(() -> ApiProblems.notFound("No PR " + n));
        if (snapshots.latest(pr).isEmpty()) {
            throw ApiProblems.notFound("PR " + n + " is not synced");
        }
        return pr;
    }

    /** The snapshot of {@code head}, or of the latest synced head when it is absent. */
    public PrSnapshot snapshot(String n, Optional<String> head) {
        PrNumber pr = number(n).orElseThrow(() -> ApiProblems.notFound("No PR " + n));
        if (head.isEmpty()) {
            return snapshots.latest(pr).orElseThrow(() -> ApiProblems.notFound("PR " + n + " is not synced"));
        }
        CommitSha sha = sha(head.get()).orElseThrow(() -> ApiProblems.notFound("Not a commit: " + head.get()));
        return snapshots.at(pr, sha).orElseThrow(() -> ApiProblems.notFound("PR " + n + " has no synced head " + sha));
    }

    /**
     * Whether a synced PR head pinned the commit: as its head, merge-base or base tip. These are the only commits the
     * code endpoints read. Snapshots are never removed, so a commit found once stays pinned, and only a commit not
     * seen yet reads the snapshot history again (A-3).
     */
    public boolean isPinned(CommitSha commit) {
        if (pinned.contains(commit)) {
            return true;
        }
        Set<CommitSha> all = new HashSet<>();
        for (PrNumber pr : snapshots.list()) {
            for (PrSnapshot snapshot : snapshots.history(pr)) {
                all.add(snapshot.head());
                all.add(snapshot.mergeBase());
                all.add(snapshot.baseTip());
            }
        }
        pinned.addAll(all);
        return all.contains(commit);
    }

    /** A repository path, or a 400 problem for one that could leave the repository. */
    public static RepoPath repoPath(String path) {
        try {
            return RepoPath.of(path);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.badRequest("Not a repository path");
        }
    }

    /** A full lowercase commit id, or empty. */
    public static Optional<CommitSha> sha(String hex) {
        try {
            return Optional.of(CommitSha.of(hex));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
