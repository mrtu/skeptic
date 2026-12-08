package dev.joao.skeptic.findings.anchors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.LineRange;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Every {@code Where} form the skill and the corpus use. */
class WhereLocationTest {

    private static WhereLocation loc(String path, LineRange... lines) {
        return new WhereLocation(path, List.of(lines));
    }

    @Test
    void singleLine() {
        assertThat(WhereLocation.parse("src/main/java/io/example/core/Calculator.java:17"))
                .containsExactly(loc("src/main/java/io/example/core/Calculator.java", LineRange.line(17)));
    }

    @Test
    void range() {
        assertThat(WhereLocation.parse("src/main/java/io/example/model/User.java:5-21"))
                .containsExactly(loc("src/main/java/io/example/model/User.java", LineRange.of(5, 21)));
    }

    @Test
    void backticksAreAccepted() {
        assertThat(WhereLocation.parse("`User.java:5-21`")).containsExactly(loc("User.java", LineRange.of(5, 21)));
    }

    @Test
    void severalLocationsKeepTheirOrder() {
        assertThat(WhereLocation.parse(
                        "EventSegmentationMeasureBuilder.java:218-239, EventSegmentationQuery.java:92-122"))
                .containsExactly(
                        loc("EventSegmentationMeasureBuilder.java", LineRange.of(218, 239)),
                        loc("EventSegmentationQuery.java", LineRange.of(92, 122)));
    }

    @Test
    void semicolonsAndWordsSeparateLocations() {
        assertThat(WhereLocation.parse("a/X.java:1130; a/Y.java:222-226 vs a/Z.java:3 and a/W.java:4"))
                .extracting(WhereLocation::path)
                .containsExactly("a/X.java", "a/Y.java", "a/Z.java", "a/W.java");
    }

    @Test
    void lineListsOnOnePath() {
        assertThat(WhereLocation.parse("SchedulerTest.java:74,93,140-142, JobTest.java:199"))
                .containsExactly(
                        loc("SchedulerTest.java", LineRange.line(74), LineRange.line(93), LineRange.of(140, 142)),
                        loc("JobTest.java", LineRange.line(199)));
    }

    @Test
    void continuationReusesThePreviousPath() {
        assertThat(WhereLocation.parse("polymon/explore/ExperimentQuery.java:1123-1128, :1149-1155 and :1188"))
                .containsExactly(loc(
                        "polymon/explore/ExperimentQuery.java",
                        LineRange.of(1123, 1128),
                        LineRange.of(1149, 1155),
                        LineRange.line(1188)));
    }

    @Test
    void continuationWithoutAPathIsIgnored() {
        assertThat(WhereLocation.parse(":12-14")).isEmpty();
    }

    @Test
    void linesWrittenAsWords() {
        assertThat(WhereLocation.parse("polymon/scheduled/materialize/BUILD lines 223-227"))
                .containsExactly(loc("polymon/scheduled/materialize/BUILD", LineRange.of(223, 227)));
    }

    @Test
    void githubLineAnchors() {
        assertThat(WhereLocation.parse("a/Foo.java#L12-L14, a/Bar.java#L3"))
                .containsExactly(loc("a/Foo.java", LineRange.of(12, 14)), loc("a/Bar.java", LineRange.line(3)));
    }

    @Test
    void enDashRange() {
        assertThat(WhereLocation.parse("Foo.java:12–14")).containsExactly(loc("Foo.java", LineRange.of(12, 14)));
    }

    @Test
    void bareBasenameIsAWholeFile() {
        List<WhereLocation> parsed = WhereLocation.parse("Calculator.java");
        assertThat(parsed).containsExactly(loc("Calculator.java"));
        assertThat(parsed.getFirst().hasLines()).isFalse();
        assertThat(parsed.getFirst().fileName()).isEqualTo("Calculator.java");
    }

    @Test
    void wholeFileWithAPathAndNoExtension() {
        assertThat(WhereLocation.parse("polymon/scheduled/BUILD (depends on x)"))
                .containsExactly(loc("polymon/scheduled/BUILD"));
        assertThat(WhereLocation.parse("BUILD")).containsExactly(loc("BUILD"));
    }

    @Test
    void notesInParenthesesAndProseAreNotLocations() {
        assertThat(
                        WhereLocation.parse(
                                "RefreshMaterialCalcJob.java:60-63 (fire-time check covers only app.deleted(), e.g. Math.max or quartz.job.*)"))
                .containsExactly(loc("RefreshMaterialCalcJob.java", LineRange.of(60, 63)));
    }

    @Test
    void urlsAreIgnored() {
        assertThat(WhereLocation.parse("PR body (https://github.com/org/repo/pull/17444:1), a/Foo.java:3"))
                .containsExactly(loc("a/Foo.java", LineRange.line(3)));
    }

    @Test
    void sentencePunctuationAfterAPathOrLines() {
        assertThat(WhereLocation.parse("polymon/handlers/ExploreService.java:550-552."))
                .containsExactly(loc("polymon/handlers/ExploreService.java", LineRange.of(550, 552)));
        assertThat(WhereLocation.parse("see a/Foo.java.")).containsExactly(loc("a/Foo.java"));
    }

    @Test
    void aTrailingSlashIsDropped() {
        assertThat(WhereLocation.parse("src/core/")).containsExactly(loc("src/core"));
    }

    @Test
    void pathsThatCannotBeRepoPathsAreIgnored() {
        assertThat(WhereLocation.parse("a/../b.java:1, a//c.java:2, d.java:3"))
                .containsExactly(loc("d.java", LineRange.line(3)));
    }

    @Test
    void aCallOnAFileLikeNameIsNotALocation() {
        assertThat(WhereLocation.parse("a/Foo.ts:3 parses response.json() and data/x.json("))
                .containsExactly(loc("a/Foo.ts", LineRange.line(3)));
        assertThat(WhereLocation.parse("response.json")).containsExactly(loc("response.json"));
    }

    @Test
    void extensionsAreLowerCase() {
        assertThat(WhereLocation.parse("Foo.JAVA")).isEmpty();
        assertThat(WhereLocation.parse("Foo.JAVA:3")).containsExactly(loc("Foo.JAVA", LineRange.line(3)));
    }

    @Test
    void leadingDotSlashIsDropped() {
        assertThat(WhereLocation.parse("./a/Foo.java:3")).containsExactly(loc("a/Foo.java", LineRange.line(3)));
    }

    @Test
    void duplicatesMerge() {
        assertThat(WhereLocation.parse("a/X.java:97, a/X.java:170, a/X.java:97"))
                .containsExactly(loc("a/X.java", LineRange.line(97), LineRange.line(170)));
    }

    @Test
    void backwardsOrZeroRangesAreDropped() {
        assertThat(WhereLocation.parse("a/X.java:20-10, a/Y.java:0")).containsExactly(loc("a/X.java"), loc("a/Y.java"));
    }

    @Test
    void hugeLineNumbersAreDropped() {
        assertThat(WhereLocation.parse("a/X.java:99999999999")).containsExactly(loc("a/X.java"));
    }

    @Test
    void numbersAndVersionsAreNotPaths() {
        assertThat(WhereLocation.parse("PR #17420 body, version 2.1.3")).isEmpty();
    }

    @Test
    void emptyWhere() {
        assertThat(WhereLocation.parse("")).isEmpty();
        assertThat(WhereLocation.parse("PR description")).isEmpty();
    }

    @Test
    void aLongLineListIsReadWithoutOverflowingTheStack() {
        // 7,000 ranges in 14,000 characters overflowed java.util.regex's recursion for a repeated group (N2-1)
        String where = "src/A.java:" + String.join(",", Collections.nCopies(7_000, "1")) + ", src/B.java:3";

        assertThat(WhereLocation.parse(where))
                .containsExactly(loc("src/A.java", LineRange.line(1)), loc("src/B.java", LineRange.line(3)));
    }

    @Test
    void aLongContinuationIsReadWithoutOverflowingTheStack() {
        String where = "src/A.java:5, :" + String.join(",", Collections.nCopies(7_000, "1"));

        assertThat(WhereLocation.parse(where)).containsExactly(loc("src/A.java", LineRange.line(5), LineRange.line(1)));
    }

    @Test
    void theRangesOfAWhereAreCapped() {
        String where = "src/A.java:"
                + IntStream.rangeClosed(1, 150).mapToObj(Integer::toString).collect(Collectors.joining(","))
                + ", src/B.java:3, src/C.java";

        List<WhereLocation> parsed = WhereLocation.parse(where);

        assertThat(parsed.getFirst().lines())
                .hasSize(WhereLocation.MAX_RANGES)
                .endsWith(LineRange.line(WhereLocation.MAX_RANGES));
        // The cap is per location
        assertThat(parsed.subList(1, 3)).containsExactly(loc("src/B.java", LineRange.line(3)), loc("src/C.java"));
    }

    @Test
    void anOverlongWhereHasNoLocations() {
        String where = "src/A.java:1 " + "x".repeat(WhereLocation.MAX_LENGTH);

        assertThat(WhereLocation.parse(where)).isEmpty();
        assertThat(WhereLocation.parse("src/A.java:1 " + "x".repeat(WhereLocation.MAX_LENGTH - 13)))
                .containsExactly(loc("src/A.java", LineRange.line(1)));
    }

    @Test
    void aRangeListStopsAtAWordCharacter() {
        assertThat(WhereLocation.parse("a/X.java:1,2x and a/Y.java:4, 5-6 lines"))
                .containsExactly(
                        loc("a/X.java", LineRange.line(1)), loc("a/Y.java", LineRange.line(4), LineRange.of(5, 6)));
    }

    @Test
    void blankPathIsRefused() {
        assertThatThrownBy(() -> new WhereLocation(" ", List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
