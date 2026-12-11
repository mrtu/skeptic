package dev.joao.skeptic.findings.annotation;

import static dev.joao.skeptic.findings.annotation.AnnotationFixture.A;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.ANCHORS;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.B;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.PR;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.anchor;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.at;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.annotation.HintAnnotations.HintAnchor;
import dev.joao.skeptic.findings.annotation.HintAnnotations.HintSource;
import dev.joao.skeptic.findings.annotation.HintAnnotations.StoredHint;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HintAnnotationsTest {

    static final JobId JOB = JobId.of("01JF00000000000000000000J1");

    static StoredHint hint(String id, String head, String kind, String text, Optional<HintAnchor> anchor) {
        return new StoredHint(id, JOB, sha(head), kind, text, "ACTIVE", anchor);
    }

    static Optional<HintAnchor> on(String commit, String path, Side side, int start, int end) {
        var a = anchor(commit, path, side, start, end, AnchorRole.PRIMARY);
        return Optional.of(new HintAnchor(side, a.path(), a.lines(), a.quotedSha256()));
    }

    static HintSource source(List<StoredHint> hints) {
        return new HintSource() {
            @Override
            public List<StoredHint> hints(PrNumber pr) {
                return pr.equals(PR) ? hints : List.of();
            }

            @Override
            public String version(PrNumber pr) {
                return "h" + hints.size();
            }
        };
    }

    static List<StoredHint> hints() {
        return List.of(
                hint("01JF00000000000000000000H1", "head", "RISK", "Check the cache", on("head", A, Side.HEAD, 5, 5)),
                hint("01JF00000000000000000000H2", "head", "intent", "x".repeat(250), on("base", B, Side.BASE, 2, 3)),
                hint("01JF00000000000000000000H3", "head", "QUESTION", "No anchor", Optional.empty()),
                hint(
                        "01JF00000000000000000000H4",
                        "head",
                        "FIX",
                        "A kind not listed yet",
                        on("head", A, Side.HEAD, 1, 1)));
    }

    static HintAnnotations provider(List<StoredHint> hints, HintAnnotations.MergeBases mergeBases) {
        return new HintAnnotations(source(hints), mergeBases, ANCHORS);
    }

    @Test
    void anAnchoredHintIsOneTargetAtItsReviewsHeadAndTheRestAreLeftOut() {
        List<Annotation> items = provider(hints(), (pr, head) -> Optional.empty())
                .annotations(at("head"))
                .items();

        assertThat(items)
                .extracting(Annotation::id)
                .containsExactly("hint:01JF00000000000000000000H1", "hint:01JF00000000000000000000H2");
        Annotation risk = items.get(0);
        assertThat(risk.kind()).isEqualTo(AnnotationKind.HINT);
        assertThat(risk.source()).isEqualTo(AnnotationSource.AGENT);
        assertThat(risk.primary().ref())
                .isEqualTo(CodeRef.lines(sha("head"), Side.HEAD, RepoPath.of(A), LineRange.line(5)));
        assertThat(risk.primary().resolved().orElseThrow().state()).isEqualTo(ResolvedRef.State.CURRENT);
        assertThat(risk.data()).isEqualTo(new AnnotationData.Hint(AnnotationData.Hint.HintKind.RISK));
        assertThat(risk.owner().id()).isEqualTo("hint-01JF00000000000000000000H1");
        assertThat(risk.provenance().job()).contains(JOB);
        assertThat(risk.title()).isEqualTo("Check the cache");
        assertThat(risk.excerpt()).isEmpty();

        Annotation base = items.get(1);
        assertThat(base.primary().ref().commit())
                .as("BASE at the query's merge-base")
                .isEqualTo(sha("base"));
        assertThat(base.title()).hasSize(Annotation.TITLE_MAX).endsWith("…");
        assertThat(base.excerpt().orElseThrow()).hasSize(250);
    }

    @Test
    void aBaseAnchorOfAnOlderReviewTakesThatHeadsMergeBaseAndIsCarried() {
        CommitSha other = sha("head");
        List<StoredHint> stored = List.of(
                hint("01JF00000000000000000000H5", "head", "RISK", "old", on("head", A, Side.HEAD, 6, 6)),
                hint("01JF00000000000000000000H6", "head", "RISK", "old base", on("base", B, Side.BASE, 2, 2)));
        List<Annotation> items = provider(
                        stored, (pr, head) -> head.equals(other) ? Optional.of(sha("base")) : Optional.empty())
                .annotations(at("head2"))
                .items();

        assertThat(items).hasSize(2);
        ResolvedRef moved = items.get(0).primary().resolved().orElseThrow();
        assertThat(moved.state()).isEqualTo(ResolvedRef.State.MOVED);
        assertThat(moved.at().orElseThrow().lines()).contains(LineRange.line(8));
        assertThat(items.get(0).provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
        assertThat(items.get(1).primary().ref().commit()).isEqualTo(sha("base"));
    }

    @Test
    void aBaseAnchorWhoseMergeBaseIsUnknownIsLeftOut() {
        List<StoredHint> stored =
                List.of(hint("01JF00000000000000000000H6", "head", "RISK", "old base", on("base", B, Side.BASE, 2, 2)));

        assertThat(provider(stored, (pr, head) -> Optional.empty())
                        .annotations(at("head2"))
                        .items())
                .isEmpty();
    }

    @Test
    void anotherKindOrSourceReadsNothing() {
        HintAnnotations provider = provider(hints(), (pr, head) -> Optional.empty());

        assertThat(provider.annotations(at("head").withKinds(Set.of(AnnotationKind.FINDING)))
                        .items())
                .isEmpty();
        assertThat(provider.annotations(at("head").withSources(Set.of(AnnotationSource.USER)))
                        .items())
                .isEmpty();
        assertThat(provider.version(PR)).isEqualTo("h4");
        assertThat(provider.kinds()).containsExactly(AnnotationKind.HINT);
    }
}
