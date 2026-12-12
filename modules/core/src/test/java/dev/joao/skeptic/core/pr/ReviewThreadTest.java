package dev.joao.skeptic.core.pr;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ReviewThreadTest {

    static final ThreadComment COMMENT = new ThreadComment("bob", "Why?", Instant.parse("2026-12-11T10:00:00Z"));

    @Test
    void theOldConstructorHasNoSideCommitsOrOriginalLine() {
        ReviewThread thread = new ReviewThread(
                "thread-1", Optional.of(RepoPath.of("A.java")), Optional.of(3), false, List.of(COMMENT));

        assertThat(thread.side()).isEmpty();
        assertThat(thread.commit()).isEmpty();
        assertThat(thread.originalCommit()).isEmpty();
        assertThat(thread.originalLine()).isEmpty();
        assertThat(thread.outdated()).isFalse();
    }

    @Test
    void keepsGitHubsPositionsAndCopiesTheComments() {
        List<ThreadComment> comments = new ArrayList<>(List.of(COMMENT));
        CommitSha commit = CommitSha.of("a".repeat(40));
        CommitSha original = CommitSha.of("b".repeat(40));
        ReviewThread thread = new ReviewThread(
                "thread-1",
                Optional.of(RepoPath.of("A.java")),
                Optional.of(9),
                false,
                comments,
                Optional.of(Side.BASE),
                Optional.of(commit),
                Optional.of(original),
                Optional.of(7),
                true);
        comments.clear();

        assertThat(thread.side()).contains(Side.BASE);
        assertThat(thread.commit()).contains(commit);
        assertThat(thread.originalCommit()).contains(original);
        assertThat(thread.originalLine()).contains(7);
        assertThat(thread.outdated()).isTrue();
        assertThat(thread.comments()).containsExactly(COMMENT);
    }
}
