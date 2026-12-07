package dev.joao.skeptic.mcp.submit;

import static dev.joao.skeptic.mcp.submit.SubmitFixture.errors;
import static dev.joao.skeptic.mcp.submit.SubmitFixture.out;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.HintKind;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.node.ObjectNode;

/** {@code submit_disposition} and {@code submit_hint}: one test per validation rule of DESIGN §8.2. */
final class SubmitDispositionAndHintToolTest {
    private final SubmitFixture f = new SubmitFixture();
    private final ToolRegistry registry = f.registry(false);

    private ObjectNode disposition(String id, String disposition, String rationale) {
        return f.mapper
                .createObjectNode()
                .put("id", id)
                .put("disposition", disposition)
                .put("rationale", rationale);
    }

    private ObjectNode hint(String kind, String text) {
        return f.mapper.createObjectNode().put("kind", kind).put("text", text);
    }

    // submit_disposition

    @Test
    void dispositionOfAPreviousFindingIsStored() {
        ToolResult r =
                registry.call(f.scope, "submit_disposition", disposition("101-B1", "fixed", "Svc.java:3 is long"));
        assertThat(out(r).path("status").asString()).isEqualTo("accepted");
        assertThat(f.findings.dispositions())
                .containsExactly(new DispositionSubmission(SubmitFixture.B1, Disposition.FIXED, "Svc.java:3 is long"));
    }

    @ParameterizedTest
    @CsvSource({"open, OPEN", "fixed, FIXED", "not-relevant, NOT_RELEVANT", "voided, VOIDED", "regressed, REGRESSED"})
    void eachOfTheFiveDispositionsMapsToItsValue(String text, Disposition expected) {
        registry.call(f.scope, "submit_disposition", disposition("101-W2", text, "because"));
        assertThat(f.findings.dispositions())
                .singleElement()
                .satisfies(d -> assertThat(d.disposition()).isEqualTo(expected));
    }

    @Test
    void dispositionOutsideTheFiveIsRefusedByTheValidationBlock() {
        ToolResult r = registry.call(f.scope, "submit_disposition", disposition("101-B1", "wontfix", "x"));
        assertThat(r.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("validation_error");
            assertThat(e.details()).hasValueSatisfying(d -> assertThat(d).contains("disposition"));
        });
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void idNotInThePreviousReviewListsThePreviousIds() {
        assertThat(errors(registry.call(f.scope, "submit_disposition", disposition("101-W9", "fixed", "x"))))
                .containsExactly("id 101-W9 is not in the previous review. Its findings are: 101-B1, 101-W2");
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void dispositionOnAFirstReviewSaysThereIsNoPreviousReview() {
        ReviewScope first = new ReviewScope(f.scope.job(), f.scope.pr(), f.scope.base(), f.scope.head(), Set.of());
        assertThat(errors(registry.call(first, "submit_disposition", disposition("101-B1", "fixed", "x"))))
                .containsExactly("id 101-B1 is not in the previous review, and this review has no previous review."
                        + " Dispositions are only for re-reviews: drop this call");
    }

    @Test
    void longListsOfPreviousIdsAreCut() {
        Set<FindingFileId> many = new HashSet<>();
        for (int n = 1; n <= 40; n++) {
            many.add(new FindingFileId(SubmitFixture.PR, Severity.NIT, n));
        }
        ReviewScope big = new ReviewScope(f.scope.job(), f.scope.pr(), f.scope.base(), f.scope.head(), many);
        assertThat(errors(registry.call(big, "submit_disposition", disposition("101-W9", "fixed", "x"))))
                .singleElement()
                .satisfies(e -> assertThat(e).contains("101-N30, ...").doesNotContain("101-N31"));
    }

    @Test
    void dispositionIdForAnotherPrIsRejected() {
        assertThat(errors(registry.call(f.scope, "submit_disposition", disposition("7-B1", "fixed", "x"))))
                .containsExactly("id 7-B1 is for PR 7, but this review is of PR 101. Use 101-B1");
    }

    @Test
    void blankRationaleIsRejected() {
        assertThat(errors(registry.call(f.scope, "submit_disposition", disposition("101-B1", "fixed", " \n"))))
                .containsExactly("rationale is blank. Say why, as in the review log");
    }

    // submit_hint

    @ParameterizedTest
    @CsvSource({"intent, INTENT", "risk, RISK", "question, QUESTION", "use-case, USE_CASE", "test-gap, TEST_GAP"})
    void eachHintKindMapsToItsValue(String text, HintKind expected) {
        assertThat(out(registry.call(f.scope, "submit_hint", hint(text, "note")))
                        .path("status")
                        .asString())
                .isEqualTo("accepted");
        assertThat(f.findings.hints())
                .singleElement()
                .satisfies(h -> assertThat(h.kind()).isEqualTo(expected));
    }

    @Test
    void hintKindOutsideTheFiveIsRefusedByTheValidationBlock() {
        ToolResult r = registry.call(f.scope, "submit_hint", hint("todo", "x"));
        assertThat(r.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void hintTextUpToOneThousandCharactersIsAccepted() {
        assertThat(out(registry.call(f.scope, "submit_hint", hint("risk", "x".repeat(1000))))
                        .path("status")
                        .asString())
                .isEqualTo("accepted");
        ToolResult tooLong = registry.call(f.scope, "submit_hint", hint("risk", "x".repeat(1001)));
        assertThat(tooLong.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("validation_error");
            assertThat(e.details())
                    .hasValueSatisfying(d -> assertThat(d).contains("text").contains("maxLength"));
        });
        assertThat(f.findings.hints()).hasSize(1);
    }

    @Test
    void blankHintTextIsRejected() {
        assertThat(errors(registry.call(f.scope, "submit_hint", hint("risk", "   "))))
                .containsExactly("text is blank. Write the hint");
    }

    @Test
    void hintAnchorIsResolvedLikeAFindingAnchor() {
        ObjectNode args = hint("question", "why long?");
        args.set("anchor", f.anchor("HEAD", "src/Svc.java", 3, 3, "  int b;", "related"));
        assertThat(errors(registry.call(f.scope, "submit_hint", args)))
                .containsExactly("anchor: line 3 of \"src/Svc.java\" at HEAD reads \"  long b;\", not \"  int b;\"."
                        + " Quote the exact lines, joined with \\n, or fix start and end");
        assertThat(f.submissions.calls).isEmpty();
    }

    @Test
    void hintAnchorNeedNotBeInTheDiffAndIsStoredWithTheUnit() {
        ObjectNode args = hint("test-gap", "no test for run()").put("unit", "U3");
        args.set("anchor", f.anchor("HEAD", "src/Svc.java", 4, 4, "  void run() {", "primary"));
        assertThat(out(registry.call(f.scope, "submit_hint", args))
                        .path("status")
                        .asString())
                .isEqualTo("accepted");
        assertThat(f.findings.hints())
                .containsExactly(new HintSubmission(
                        HintKind.TEST_GAP,
                        Optional.of(new AnchorInput(
                                Side.HEAD,
                                RepoPath.of("src/Svc.java"),
                                LineRange.line(4),
                                "  void run() {",
                                AnchorRole.PRIMARY)),
                        Optional.of("U3"),
                        "no test for run()"));
    }

    @Test
    void hintAnchorOnAMissingFileIsRejected() {
        ObjectNode args = hint("risk", "x");
        args.set("anchor", f.anchor("BASE", "src/New.java", 1, 1, "class New {}", "related"));
        assertThat(errors(registry.call(f.scope, "submit_hint", args)))
                .containsExactly(
                        "anchor: \"src/New.java\" does not exist at BASE. It exists at HEAD: set side to HEAD");
    }

    @Test
    void hintWithoutAnAnchorTouchesNoGit() {
        registry.call(f.scope, "submit_hint", hint("intent", "rename"));
        assertThat(f.git.calls).isEmpty();
        assertThat(f.submissions.calls).hasSize(1);
    }
}
