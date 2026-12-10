package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StalenessTest {
    private static final RepoPath FILE = RepoPath.of("a/A.java");

    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("a/A.java", "abcd\n", "big.txt", "0123456789"))
            .change("same-size", "base", Map.of("a/A.java", "abce\n"))
            .change("longer", "base", Map.of("a/A.java", "abcd and more\n"))
            .change("unrelated", "base", Map.of("b.txt", "x"))
            .without("gone", "base", "a/A.java")
            .change("big-changed", "base", Map.of("big.txt", "9876543210"))
            .build());

    private CommitSha sha(String name) {
        return git.sha(name);
    }

    @Test
    void aFileWithTheSameBlobIsFresh() {
        Staleness s = new Staleness(git, 100);
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(FILE), sha("unrelated")))
                .isFalse();
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(FILE), sha("base")))
                .isFalse();
    }

    @Test
    void aFileWithOtherContentOfTheSameSizeIsStale() {
        assertThat(new Staleness(git, 100).stale(Optional.of(sha("base")), Optional.of(FILE), sha("same-size")))
                .isTrue();
    }

    @Test
    void aFileOfAnotherSizeIsStale() {
        assertThat(new Staleness(git, 100).stale(Optional.of(sha("base")), Optional.of(FILE), sha("longer")))
                .isTrue();
    }

    @Test
    void aFileGoneAtTheViewedCommitIsStale() {
        assertThat(new Staleness(git, 100).stale(Optional.of(sha("base")), Optional.of(FILE), sha("gone")))
                .isTrue();
    }

    @Test
    void aFileMissingAtTheOverlayCommitIsStale() {
        assertThat(new Staleness(git, 100).stale(Optional.of(sha("gone")), Optional.of(FILE), sha("base")))
                .isTrue();
    }

    @Test
    void aFileGoneAtBothIsStaleEvenAtTheOverlayCommit() {
        assertThat(new Staleness(git, 100).stale(Optional.of(sha("gone")), Optional.of(FILE), sha("gone")))
                .isTrue();
    }

    @Test
    void noOverlayCommitOrNoFileIsStale() {
        Staleness s = new Staleness(git, 100);
        assertThat(s.stale(Optional.empty(), Optional.of(FILE), sha("base"))).isTrue();
        assertThat(s.stale(Optional.of(sha("base")), Optional.empty(), sha("base")))
                .isTrue();
    }

    @Test
    void aFileOverTheCompareLimitIsStaleUnlessTheCommitsAreTheSame() {
        RepoPath big = RepoPath.of("big.txt");
        Staleness s = new Staleness(git, 9);
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(big), sha("unrelated")))
                .as("the same blob, but too big to compare")
                .isTrue();
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(big), sha("base")))
                .isFalse();
        Staleness atLimit = new Staleness(git, 10);
        assertThat(atLimit.stale(Optional.of(sha("base")), Optional.of(big), sha("unrelated")))
                .isFalse();
        assertThat(atLimit.stale(Optional.of(sha("base")), Optional.of(big), sha("big-changed")))
                .isTrue();
    }

    @Test
    void answersAreCachedAndGitFailuresAreStaleButNotCached() {
        CountingGit counting = new CountingGit(git);
        Staleness s = new Staleness(counting, 100);
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(FILE), sha("same-size")))
                .isTrue();
        int calls = counting.calls.get();
        assertThat(calls).isPositive();
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(FILE), sha("same-size")))
                .isTrue();
        assertThat(counting.calls.get()).isEqualTo(calls);

        counting.failing = true;
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(FILE), sha("unrelated")))
                .isTrue();
        counting.failing = false;
        assertThat(s.stale(Optional.of(sha("base")), Optional.of(FILE), sha("unrelated")))
                .isFalse();
    }

    /** Counts blob reads and can fail them. */
    private static final class CountingGit implements GitObjects {
        private final GitObjects delegate;
        final AtomicInteger calls = new AtomicInteger();
        volatile boolean failing;

        CountingGit(GitObjects delegate) {
            this.delegate = delegate;
        }

        private void count() {
            calls.incrementAndGet();
            if (failing) {
                throw new IllegalStateException("git failed");
            }
        }

        @Override
        public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
            count();
            return delegate.blob(commit, path);
        }

        @Override
        public OptionalLong blobSize(CommitSha commit, RepoPath path) {
            count();
            return delegate.blobSize(commit, path);
        }

        @Override
        public Optional<CommitSha> resolve(String ref) {
            return delegate.resolve(ref);
        }

        @Override
        public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
            return delegate.mergeBase(a, b);
        }

        @Override
        public List<RepoPath> files(CommitSha commit, String glob) {
            return delegate.files(commit, glob);
        }

        @Override
        public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
            return delegate.isAncestor(ancestor, descendant);
        }

        @Override
        public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
            return delegate.grep(commit, pattern, pathGlob, limit);
        }

        @Override
        public List<LogEntry> log(CommitSha commit, RepoPath path, int limit) {
            return delegate.log(commit, path, limit);
        }

        @Override
        public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
            return delegate.blame(commit, path, lines);
        }
    }
}
