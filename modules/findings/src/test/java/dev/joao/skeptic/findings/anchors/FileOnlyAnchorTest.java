package dev.joao.skeptic.findings.anchors;

import static dev.joao.skeptic.findings.anchors.AnchorRepo.CORE;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.GUIDE;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.OLD;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.THING;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.USER;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.UTIL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.findings.anchors.LocationResult.Placed;
import dev.joao.skeptic.findings.anchors.LocationResult.Placement;
import dev.joao.skeptic.reviewfile.Finding;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Anchors from {@code Where} for a finding written at the current head (DESIGN §7.7, "In file only"). */
class FileOnlyAnchorTest {
    static final FindingFileId W1 = new FindingFileId(PrNumber.of(101), Severity.WARNING, 1);

    private final InMemoryGit git = AnchorRepo.git();
    private final AnchorService service = AnchorService.create(git, git, git);
    private final Heads h1 = new Heads(git.sha("h1"), git.sha("m0"));

    static Finding finding(FindingFileId id, Optional<String> where) {
        return new Finding(
                id,
                id.letter(),
                "A title",
                where,
                Optional.empty(),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
    }

    private WhereAnchors anchor(String where) {
        return service.anchorFromFile(finding(W1, Optional.of(where)), List.of(), Optional.empty(), h1);
    }

    @Test
    void fullPathRangeIsAnchoredAtTheHead() {
        WhereAnchors result = anchor("src/core/Calculator.java:4-5");

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.CURRENT_HEAD);
        assertThat(result.writtenAt()).isEqualTo(git.sha("h1"));
        DerivedAnchor d = result.anchors().getFirst();
        assertThat(d.anchor())
                .isEqualTo(new Anchor(
                        git.sha("h1"),
                        RepoPath.of(CORE),
                        Side.HEAD,
                        LineRange.of(4, 5),
                        RemapTest.sha256("core4\ncore5 changed"),
                        AnchorRole.PRIMARY,
                        true));
        assertThat(d.quotedText()).isEqualTo("core4\ncore5 changed");
        assertThat(result.locations().getFirst().lines())
                .extracting(Placed::placement)
                .containsExactly(Placement.AT_HEAD);
    }

    @Test
    void toInputCarriesTheSameFields() {
        DerivedAnchor d = anchor("src/core/Calculator.java:4-5").anchors().getFirst();

        assertThat(d.toInput())
                .isEqualTo(new AnchorInput(
                        Side.HEAD, RepoPath.of(CORE), LineRange.of(4, 5), "core4\ncore5 changed", AnchorRole.PRIMARY));
    }

    @Test
    void uniqueBasenameResolvesWithinTheChangedFiles() {
        WhereAnchors result = anchor("User.java:21");

        assertThat(result.locations().getFirst().resolution())
                .isEqualTo(new PathResolution.Resolved(RepoPath.of(USER)));
        assertThat(result.anchors()).singleElement().satisfies(d -> {
            assertThat(d.anchor().path()).isEqualTo(RepoPath.of(USER));
            assertThat(d.quotedText()).isEqualTo("user21");
        });
    }

    @Test
    void ambiguousBasenameIsReportedNotGuessed() {
        WhereAnchors result = anchor("Calculator.java:3");

        assertThat(result.anchors()).isEmpty();
        assertThat(result.ambiguous())
                .singleElement()
                .satisfies(l -> assertThat(l.resolution())
                        .isEqualTo(new PathResolution.Ambiguous(List.of(RepoPath.of(CORE), RepoPath.of(UTIL)))));
        assertThat(result.locations().getFirst().lines()).isEmpty();
    }

    @Test
    void absentBasenameHasNoAnchor() {
        WhereAnchors result = anchor("Missing.java:3");

        assertThat(result.anchors()).isEmpty();
        assertThat(result.ambiguous()).isEmpty();
        assertThat(result.locations().getFirst().resolution()).isEqualTo(new PathResolution.Absent());
    }

    @Test
    void basenameOfAnUnchangedFileIsNeverResolved() {
        assertThat(anchor("Guide.md:2").locations().getFirst().resolution()).isEqualTo(new PathResolution.Absent());
    }

    @Test
    void fullPathOfAnUnchangedFileIsRelatedContext() {
        WhereAnchors result = anchor("src/model/User.java:1, docs/Guide.md:2");

        assertThat(result.anchors()).hasSize(2);
        DerivedAnchor context = result.anchors().get(1);
        assertThat(context.anchor().path()).isEqualTo(RepoPath.of(GUIDE));
        assertThat(context.anchor().role()).isEqualTo(AnchorRole.RELATED);
        assertThat(context.quotedText()).isEqualTo("guide2");
    }

    @Test
    void fullPathThatExistsNowhereIsAbsent() {
        assertThat(anchor("src/nowhere/X.java:2").locations().getFirst().resolution())
                .isEqualTo(new PathResolution.Absent());
    }

    @Test
    void wholeFileResolvesWithoutAnAnchor() {
        WhereAnchors result = anchor("Thing.java");

        LocationResult only = result.locations().getFirst();
        assertThat(only.resolution()).isEqualTo(new PathResolution.Resolved(RepoPath.of(THING)));
        assertThat(only.wholeFile()).isTrue();
        assertThat(result.anchors()).isEmpty();
        assertThat(anchor("Missing.java").locations().getFirst().wholeFile()).isFalse();
        assertThat(anchor("User.java:1").locations().getFirst().wholeFile()).isFalse();
    }

    @Test
    void linesPastTheEndAreReported() {
        WhereAnchors result = anchor("User.java:20-22, User.java:21");

        assertThat(result.locations().getFirst().lines())
                .extracting(Placed::placement)
                .containsExactly(Placement.PAST_END, Placement.AT_HEAD);
        assertThat(result.anchors())
                .singleElement()
                .satisfies(d -> assertThat(d.anchor().role()).isEqualTo(AnchorRole.PRIMARY));
    }

    @Test
    void lastLineOfAFileIsInside() {
        assertThat(anchor("User.java:21").anchors()).hasSize(1);
        assertThat(anchor("User.java:22").anchors()).isEmpty();
    }

    @Test
    void aFileWithoutAFinalNewlineKeepsItsLastLine() {
        WhereAnchors result = anchor("Bare.txt:3, Bare.txt:4");

        assertThat(result.anchors())
                .singleElement()
                .satisfies(d -> assertThat(d.quotedText()).isEqualTo("c"));
        assertThat(result.locations().getFirst().lines())
                .extracting(Placed::placement)
                .containsExactly(Placement.AT_HEAD, Placement.PAST_END);
    }

    @Test
    void anEmptyFileHasNoLines() {
        assertThat(anchor("Empty.txt:1").locations().getFirst().lines())
                .extracting(Placed::placement)
                .containsExactly(Placement.PAST_END);
    }

    @Test
    void noWhereNeedsNoDiff() {
        DiffSource failing = (base, head) -> {
            throw new AssertionError("no diff expected");
        };
        AnchorService noDiffs = AnchorService.create(git, failing, git);

        WhereAnchors result = noDiffs.anchorFromFile(finding(W1, Optional.empty()), List.of(), Optional.empty(), h1);
        WhereAnchors prose =
                noDiffs.anchorFromFile(finding(W1, Optional.of("PR body")), List.of(), Optional.empty(), h1);

        assertThat(result.locations()).isEmpty();
        assertThat(prose.locations()).isEmpty();
    }

    @Test
    void aBrokenDiffAtTheCurrentHeadPropagates() {
        DiffSource failing = (base, head) -> {
            throw new IllegalArgumentException("unknown commit");
        };
        AnchorService broken = AnchorService.create(git, failing, git);

        assertThatThrownBy(() ->
                        broken.anchorFromFile(finding(W1, Optional.of("User.java:1")), List.of(), Optional.empty(), h1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aDeletedFileIsAnchoredOnTheBaseSide() {
        DerivedAnchor d = anchor("Old.java:2-3").anchors().getFirst();

        assertThat(d.anchor().side()).isEqualTo(Side.BASE);
        assertThat(d.anchor().commit()).isEqualTo(git.sha("m0"));
        assertThat(d.anchor().path()).isEqualTo(RepoPath.of(OLD));
        assertThat(d.quotedText()).isEqualTo("old2\nold3");
    }

    @Test
    void theFirstAnchorInWhereOrderIsPrimary() {
        WhereAnchors result = anchor("Calculator.java:3, Missing.java:1, User.java:1-2, src/core/Calculator.java:1");

        assertThat(result.anchors())
                .extracting(d -> d.anchor().path().value(), d -> d.anchor().role())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(USER, AnchorRole.PRIMARY),
                        org.assertj.core.groups.Tuple.tuple(CORE, AnchorRole.RELATED));
        assertThat(result.coreAnchors()).extracting(Anchor::derived).containsOnly(true);
    }

    @Test
    void severalRangesOnOnePathEachGetAnAnchor() {
        assertThat(anchor("User.java:1,3-4").anchors())
                .extracting(d -> d.anchor().lines())
                .containsExactly(LineRange.line(1), LineRange.of(3, 4));
    }

    @Test
    void noWhereMeansNoLocations() {
        WhereAnchors result = service.anchorFromFile(finding(W1, Optional.empty()), List.of(), Optional.empty(), h1);

        assertThat(result.locations()).isEmpty();
        assertThat(result.anchors()).isEmpty();
        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.CURRENT_HEAD);
    }

    @Test
    void anchoredPlacementsNeedAnAnchorAndOthersMustNotHaveOne() {
        DerivedAnchor d = anchor("User.java:1").anchors().getFirst();
        assertThatThrownBy(() -> new Placed(LineRange.line(1), Placement.AT_HEAD, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Placed(LineRange.line(1), Placement.MAPPED, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Placed(LineRange.line(1), Placement.MOVED, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        for (Placement p : List.of(Placement.LOST, Placement.PAST_END)) {
            assertThatThrownBy(() -> new Placed(LineRange.line(1), p, Optional.of(d)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
