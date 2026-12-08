package dev.joao.skeptic.app.api.diff;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GIT;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The diff cache and the large-diff limit, without Spring. */
class DiffHelpersTest {

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    void oneGitDiffServesEveryRequestOfAHead() {
        List<CommitSha> heads = new ArrayList<>();
        DiffSource counting = (base, head) -> {
            heads.add(head);
            return GIT.diff(base, head);
        };
        PrDiffs diffs = new PrDiffs(counting);

        PrDiff first = diffs.of(snapshot(1, "head", SYNCED));
        assertThat(diffs.of(snapshot(2, "head", SYNCED)))
                .as("same commits, any PR")
                .isSameAs(first);
        assertThat(heads).hasSize(1);

        diffs.of(snapshot(1, "head2", SYNCED));
        assertThat(heads).hasSize(2);
    }

    @Test
    void theCacheKeepsTheLatestFew() {
        List<CommitSha> heads = new ArrayList<>();
        PrDiffs diffs = new PrDiffs((base, head) -> {
            heads.add(head);
            return new PrDiff(base, head, List.of());
        });
        List<String> names = List.of("head", "head2", "tip", "other", "base");
        names.forEach(name -> diffs.of(snapshot(1, name, SYNCED)));
        assertThat(PrDiffs.CACHED).isEqualTo(4);
        assertThat(heads).hasSize(5);

        diffs.of(snapshot(1, "base", SYNCED));
        assertThat(heads).as("the newest is kept").hasSize(5);
        diffs.of(snapshot(1, "head", SYNCED));
        assertThat(heads).as("the eldest was dropped").hasSize(6);
    }

    @Test
    void aDiffIsTooLargePastTheLineOrByteLimit() {
        assertThat(DiffController.tooLarge(added(DiffController.MAX_CHANGED_LINES, "x")))
                .isFalse();
        assertThat(DiffController.tooLarge(added(DiffController.MAX_CHANGED_LINES + 1, "x")))
                .isTrue();

        // Few lines, but long ones: 1 MiB of text including newlines
        int perLine = 1023;
        int lines = (int) (DiffController.MAX_DIFF_TEXT_BYTES / (perLine + 1));
        assertThat(DiffController.tooLarge(added(lines, "y".repeat(perLine)))).isFalse();
        assertThat(DiffController.tooLarge(added(lines + 1, "y".repeat(perLine))))
                .isTrue();
    }

    private static FileDiff added(int count, String text) {
        List<DiffLine> lines = IntStream.rangeClosed(1, count)
                .mapToObj(i -> DiffLine.added(i, text))
                .toList();
        return new FileDiff(
                ChangeType.ADDED,
                Optional.empty(),
                Optional.of(RepoPath.of("gen.txt")),
                Optional.empty(),
                Optional.of("100644"),
                0,
                false,
                List.of(new Hunk(0, 0, 1, count, lines)));
    }
}
