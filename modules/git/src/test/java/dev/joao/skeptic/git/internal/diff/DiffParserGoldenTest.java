package dev.joao.skeptic.git.internal.diff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Parses real {@code git diff} output kept in {@code src/test/resources/diff/} (made by {@code generate.sh} there)
 * and compares whole {@link FileDiff}s, so a wrong path, mode, flag or line number fails.
 */
class DiffParserGoldenTest {
    private static final CommitSha FROM = CommitSha.of("1".repeat(40));
    private static final CommitSha TO = CommitSha.of("2".repeat(40));

    private static PrDiff parse(String golden) {
        try (InputStream in =
                Objects.requireNonNull(DiffParserGoldenTest.class.getResourceAsStream("/diff/" + golden), golden)) {
            return UnifiedDiffParser.parse(FROM, TO, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FileDiff only(String golden) {
        PrDiff diff = parse(golden);
        assertThat(diff.files()).hasSize(1);
        return diff.files().getFirst();
    }

    private static Optional<RepoPath> p(String path) {
        return Optional.of(RepoPath.of(path));
    }

    private static FileDiff modified(String path, String mode, Hunk... hunks) {
        return new FileDiff(
                ChangeType.MODIFIED, p(path), p(path), Optional.of(mode), Optional.of(mode), 0, false, List.of(hunks));
    }

    /** {@code @@ -1 +1 @@} replacing one line. */
    private static Hunk oneLine(String before, String after) {
        return new Hunk(1, 1, 1, 1, List.of(DiffLine.removed(1, before), DiffLine.added(1, after)));
    }

    @Test
    void nonAsciiPathIsDecodedAsUtf8() {
        assertThat(only("non-ascii.diff"))
                .isEqualTo(modified(
                        "café.txt",
                        "100644",
                        new Hunk(
                                1,
                                2,
                                1,
                                2,
                                List.of(
                                        DiffLine.context(1, 1, "one"),
                                        DiffLine.removed(2, "two"),
                                        DiffLine.added(2, "two changed")))));
    }

    @Test
    void tabInPathIsDecoded() {
        assertThat(only("tab.diff")).isEqualTo(modified("t\tab.txt", "100644", oneLine("tabbed", "tabbed changed")));
    }

    @Test
    void quoteInPathIsDecoded() {
        assertThat(only("quote.diff")).isEqualTo(modified("q\"t.txt", "100644", oneLine("quoted", "quoted changed")));
    }

    @Test
    void directoryEndingInBIsNotSplitOnTheHeader() {
        // diff --git a/x b/c.txt b/x b/c.txt: the --- and +++ lines carry the path, with a trailing tab
        assertThat(only("b-directory.diff"))
                .isEqualTo(modified("x b/c.txt", "100644", oneLine("spaced", "spaced changed")));
    }

    @Test
    void headerOnlyModeChangeInABDirectorySplitsTheHeaderInHalf() {
        assertThat(only("b-directory-mode.diff"))
                .isEqualTo(new FileDiff(
                        ChangeType.MODIFIED,
                        p("y b/run.sh"),
                        p("y b/run.sh"),
                        Optional.of("100644"),
                        Optional.of("100755"),
                        0,
                        false,
                        List.of()));
    }

    @Test
    void headerOnlyEmptyNewFileInABDirectory() {
        assertThat(only("b-directory-empty.diff"))
                .isEqualTo(new FileDiff(
                        ChangeType.ADDED,
                        Optional.empty(),
                        p("x b/empty.txt"),
                        Optional.empty(),
                        Optional.of("100644"),
                        0,
                        false,
                        List.of()));
    }

    @Test
    void headerOnlyBinaryInABDirectory() {
        assertThat(only("b-directory-binary.diff"))
                .isEqualTo(new FileDiff(
                        ChangeType.MODIFIED,
                        p("x b/pic.png"),
                        p("x b/pic.png"),
                        Optional.of("100644"),
                        Optional.of("100644"),
                        0,
                        true,
                        List.of()));
    }

    @Test
    void renamedNonAsciiFileKeepsBothPathsDecoded() {
        assertThat(only("rename-non-ascii.diff"))
                .isEqualTo(new FileDiff(
                        ChangeType.RENAMED,
                        p("résumé.md"),
                        p("naïve.md"),
                        Optional.of("100644"),
                        Optional.of("100644"),
                        54,
                        false,
                        List.of(new Hunk(
                                2,
                                4,
                                2,
                                4,
                                List.of(
                                        DiffLine.context(2, 2, "r2"),
                                        DiffLine.context(3, 3, "r3"),
                                        DiffLine.context(4, 4, "r4"),
                                        DiffLine.removed(5, "r5"),
                                        DiffLine.added(5, "r5 edited"))))));
    }

    @Test
    void deletedFileCarriesItsRemovedLines() {
        FileDiff deleted = only("deleted.diff");
        assertThat(deleted)
                .isEqualTo(new FileDiff(
                        ChangeType.DELETED,
                        p("deleted.txt"),
                        Optional.empty(),
                        Optional.of("100644"),
                        Optional.empty(),
                        0,
                        false,
                        List.of(new Hunk(
                                1,
                                3,
                                0,
                                0,
                                List.of(
                                        DiffLine.removed(1, "gone 1"),
                                        DiffLine.removed(2, "gone 2"),
                                        DiffLine.removed(3, "gone 3"))))));
        assertThat(deleted.deletions()).isEqualTo(3);
    }

    @Test
    void binaryFileHasNoHunks() {
        assertThat(only("binary.diff"))
                .isEqualTo(new FileDiff(
                        ChangeType.MODIFIED,
                        p("image.png"),
                        p("image.png"),
                        Optional.of("100644"),
                        Optional.of("100644"),
                        0,
                        true,
                        List.of()));
    }

    @Test
    void wholeDiffParsesEveryFileInPathOrder() {
        PrDiff diff = parse("all.diff");
        assertThat(diff.mergeBase()).isEqualTo(FROM);
        assertThat(diff.head()).isEqualTo(TO);
        assertThat(diff.files())
                .containsExactly(
                        only("non-ascii.diff"),
                        only("deleted.diff"),
                        only("binary.diff"),
                        only("rename-non-ascii.diff"),
                        only("quote.diff"),
                        only("tab.diff"),
                        only("b-directory.diff"),
                        only("b-directory-empty.diff"),
                        only("b-directory-binary.diff"),
                        only("b-directory-mode.diff"));
    }

    @Test
    void decodesEveryCEscape() {
        assertThat(UnifiedDiffParser.unquote("\"a\\tb\\nc\\\"d\\\\e\\303\\251\\a\\b\\f\\r\\v\""))
                .isEqualTo("a\tb\nc\"d\\eé\u0007\b\f\r\u000b");
        // a four-byte character, to check octal bytes are joined before decoding
        assertThat(UnifiedDiffParser.unquote("\"\\360\\237\\230\\200.txt\"")).isEqualTo("😀.txt");
        // with core.quotePath=false git prints UTF-8 as is, inside quotes when something else needs escaping
        assertThat(UnifiedDiffParser.unquote("\"café\\t.txt\"")).isEqualTo("café\t.txt");
        assertThat(UnifiedDiffParser.unquote("plain.txt")).isEqualTo("plain.txt");
    }

    @Test
    void malformedQuotingIsAnError() {
        assertThatThrownBy(() -> UnifiedDiffParser.unquote("\"unterminated")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> UnifiedDiffParser.unquote("\"bad \\q escape\""))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void ambiguousHeaderIsAnErrorNotAGuess() {
        // a header-only entry whose halves differ cannot be split safely
        String text = "diff --git a/x b/y b/z\nold mode 100644\nnew mode 100755\n";
        assertThatThrownBy(() -> UnifiedDiffParser.parse(FROM, TO, text)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void hunkLinesAreCountedSoContentThatLooksLikeAHeaderStaysContent() {
        // the removed line's text is "-- a" and an added line's text is "@@ x": both are content by the counts
        String text = """
                diff --git a/f.txt b/f.txt
                index 1111111111111111111111111111111111111111..2222222222222222222222222222222222222222 100644
                --- a/f.txt
                +++ b/f.txt
                @@ -1,2 +1,2 @@
                --- a
                +@@ x
                 keep
                """;
        FileDiff file = UnifiedDiffParser.parse(FROM, TO, text).files().getFirst();
        assertThat(file.hunks().getFirst().lines())
                .containsExactly(
                        DiffLine.removed(1, "-- a"), DiffLine.added(1, "@@ x"), DiffLine.context(2, 2, "keep"));
    }

    @Test
    void truncatedHunkIsAnError() {
        String text = """
                diff --git a/f.txt b/f.txt
                --- a/f.txt
                +++ b/f.txt
                @@ -1,3 +1,3 @@
                 one
                """;
        assertThatThrownBy(() -> UnifiedDiffParser.parse(FROM, TO, text)).isInstanceOf(IllegalStateException.class);
    }
}
