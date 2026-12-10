package dev.joao.skeptic.findings.internal.draft;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.anchors.Heads;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DraftLinesTest {
    private static final String FILE = "a/File.txt";

    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of(FILE, "one\ntwo\n"))
            .change("h1", "base", Map.of(FILE, "one\ntwo\nthree\n"))
            .change("h2", "h1", Map.of(FILE, "one\ntwo\nthree\nfour\n"))
            .change("h3", "h2", Map.of(FILE, "1\n"))
            .change("h4", "h3", Map.of(FILE, "1\n2\n"))
            .change("h5", "h4", Map.of(FILE, "1\n2\n3\n"))
            .build());

    private final List<CommitSha> diffed = new ArrayList<>();
    private final DiffSource counting = (base, head) -> {
        diffed.add(head);
        return git.diff(base, head);
    };
    private final DraftLines lines = new DraftLines(git, counting);

    private Heads heads(String head) {
        return new Heads(git.sha(head), git.sha("base"));
    }

    @Test
    void theChangedFilesOfAHeadAreReadOnceAndTheLastFourKept() {
        lines.at(heads("h1"));
        lines.at(heads("h1"));
        assertThat(diffed).hasSize(1);

        for (String head : List.of("h2", "h3", "h4", "h5")) {
            lines.at(heads(head));
        }
        assertThat(diffed).hasSize(5);
        // h1 was the eldest of five, so it is read again. h5 is still kept
        lines.at(heads("h5"));
        assertThat(diffed).hasSize(5);
        lines.at(heads("h1"));
        assertThat(diffed).hasSize(6);
    }

    @Test
    void theHashIsOfTheLinesJoinedWithNewlinesAsAnAnchorsIs() {
        DraftLines.Check check = lines.at(heads("h2")).check(RepoPath.of(FILE), Side.HEAD, LineRange.of(2, 3));

        assertThat(check).isEqualTo(new DraftLines.Check.Located(DraftLines.sha256("two\nthree")));
    }

    @Test
    void theBaseSideReadsTheMergeBase() {
        DraftLines.Reads reads = lines.at(heads("h2"));

        assertThat(reads.check(RepoPath.of(FILE), Side.BASE, LineRange.of(2, 2)))
                .isEqualTo(new DraftLines.Check.Located(DraftLines.sha256("two")));
        assertThat(reads.check(RepoPath.of(FILE), Side.BASE, LineRange.of(3, 3)))
                .isInstanceOf(DraftLines.Check.Refused.class);
    }

    @Test
    void aFileWithNoFinalNewlineCountsItsLastLine() {
        assertThat(DraftLines.lines("a\nb".getBytes(StandardCharsets.UTF_8))).containsExactly("a", "b");
        assertThat(DraftLines.lines("a\nb\n".getBytes(StandardCharsets.UTF_8))).containsExactly("a", "b");
        assertThat(DraftLines.lines(new byte[0])).isEmpty();
    }

    @Test
    void textIsCleanedOfControlCharactersButNotOfFormatCharacters() {
        assertThat(DraftText.clean("a\tb\nc\r\u0000\u001F\u007F\u0080\u009F d")).isEqualTo("a\tb\nc d");
        assertThat(DraftText.clean("‮​⁦﻿😀")).isEqualTo("‮​⁦﻿😀");
    }

    @Test
    void generatedTextIsCutToTheLimitWithANote() {
        String exact = "x".repeat(65_536);
        assertThat(DraftText.capped(exact)).isSameAs(exact);
        String cut = DraftText.capped(exact + "y");
        assertThat(DraftText.length(cut)).isEqualTo(65_536);
        assertThat(cut).endsWith("(Cut at GitHub's limit.)");
    }

    @Test
    void aDiffOfNoFilesLeavesNothingToCommentOn() {
        DraftLines none = new DraftLines(git, (base, head) -> new PrDiff(base, head, List.of()));

        assertThat(none.at(heads("h1")).check(RepoPath.of(FILE), Side.HEAD, LineRange.of(1, 1)))
                .isInstanceOf(DraftLines.Check.Refused.class);
    }
}
