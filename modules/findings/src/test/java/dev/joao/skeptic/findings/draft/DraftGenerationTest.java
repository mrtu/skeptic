package dev.joao.skeptic.findings.draft;

import static dev.joao.skeptic.findings.draft.DraftFixture.CALC;
import static dev.joao.skeptic.findings.draft.DraftFixture.GUIDE;
import static dev.joao.skeptic.findings.draft.DraftFixture.LOGO;
import static dev.joao.skeptic.findings.draft.DraftFixture.README;
import static dev.joao.skeptic.findings.draft.DraftFixture.USER;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.PrNumber;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Generation over {@code fixtures/review-files/}, against golden drafts in {@code src/test/resources/draft/}. Run with
 * {@code SKEPTIC_GOLDENS_UPDATE=true} in the environment to rewrite them, then read the diff.
 */
class DraftGenerationTest {
    private static final Path GOLDENS = Path.of("src/test/resources/draft");

    private final DraftFixture f = new DraftFixture();

    @AfterEach
    void close() {
        f.close();
    }

    @Test
    void aReviewGivesItsSummaryVerdictAndACommentPerOpenBlockerAndWarning() throws IOException {
        byte[] bytes = f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();

        ReviewDraft draft = f.get();

        golden("review", draft);
        assertThat(draft.event()).isEqualTo(DraftEvent.APPROVE);
        assertThat(draft.bodyOrigin()).isEqualTo(DraftOrigin.AGENT);
        assertThat(draft.version()).isZero();
        assertThat(draft.outdated()).isFalse();
        assertThat(draft.generatedFrom()).hasValueSatisfying(g -> {
            assertThat(g.sha256()).isEqualTo(DraftFixture.sha256(bytes));
            assertThat(g.at()).isEqualTo(f.clock.instant());
        });
        // The user's decision: blockers and warnings are line comments, suggestions and nits are in the summary
        assertThat(draft.comments()).extracting(DraftComment::id).containsExactly("101-W1", "101-W2");
        assertThat(draft.body())
                .contains("## Suggestions and nits", "101-S1 - ", "101-S2 - ", "101-N1 - ")
                .doesNotContain("101-W1 - ");
        DraftComment w1 = draft.comments().getFirst();
        assertThat(w1.finding()).isPresent();
        assertThat(w1.path().value()).isEqualTo(CALC);
        assertThat(w1.lines().toString()).isEqualTo("9");
        assertThat(w1.origin()).isEqualTo(DraftOrigin.AGENT);
        assertThat(w1.posted()).isFalse();
        assertThat(w1.anchorState()).isEmpty();
    }

    @Test
    void aReReviewLeavesOutWhatWasFixedAndCommentsOnTheRegressed() throws IOException {
        f.promote("NO-ISSUE_pr_101_rereview.md");
        f.finding("101-W1", FindingStatus.FIXED, "head", CALC, 9, 9);
        f.finding("101-W2", FindingStatus.OPEN, "head", USER, 5, 21);
        f.finding("101-W3", FindingStatus.REGRESSED, "head", CALC, 17, 17);
        f.finding("101-S1", FindingStatus.NOT_RELEVANT, "head", USER, 5, 5);
        f.finding("101-S2", FindingStatus.OPEN, "head", README, 1, 1);
        f.finding("101-N1", FindingStatus.VOIDED, "head", DraftFixture.HELPER, 1, 1);

        ReviewDraft draft = f.get();

        golden("rereview", draft);
        assertThat(draft.comments()).extracting(DraftComment::id).containsExactly("101-W2", "101-W3");
        assertThat(draft.body()).contains("101-S2 - ").doesNotContain("101-W1 - ", "101-S1 - ", "101-N1 - ");
    }

    @Test
    void aFileTheLinterFailsStillGivesADraftReadOnly() throws IOException {
        f.promote("FAIL_wrong_section.md");
        f.finding("101-W1", FindingStatus.OPEN, "head", CALC, 9, 9);

        ReviewDraft draft = f.get();

        golden("lint-failing", draft);
        assertThat(draft.comments()).extracting(DraftComment::id).containsExactly("101-W1");
    }

    @Test
    void findingsNoCommentCanTakeGoInTheBodyUnderOtherFindings() throws IOException {
        f.promote("NO-ISSUE_pr_101_review.md");
        // W1 anchored in a file the PR did not change, W2 with no anchor at all
        f.finding("101-W1", FindingStatus.OPEN, "head", GUIDE, 1, 1);
        f.unanchored("101-W2", FindingStatus.OPEN);

        ReviewDraft draft = f.get();

        golden("no-anchor", draft);
        assertThat(draft.comments()).isEmpty();
        assertThat(draft.body()).contains("## Other findings", "101-W1 - ", "101-W2 - ");
    }

    @Test
    void aFindingTheStoreDoesNotHaveGoesInTheBodyByItsStatusInTheFile() {
        f.promote("NO-ISSUE_pr_101_review.md");

        ReviewDraft draft = f.get();

        assertThat(draft.comments()).isEmpty();
        assertThat(draft.body()).contains("## Other findings", "101-W1 - ", "101-W2 - ", "101-S1 - ");
    }

    @Test
    void anAnchorAtAnOlderHeadIsCarriedToTheDraftsHead() {
        f.sync("head2");
        f.promote("NO-ISSUE_pr_101_review.md");
        f.finding("101-W1", FindingStatus.OPEN, "head", CALC, 9, 9);
        f.finding("101-W2", FindingStatus.OPEN, "head", USER, 5, 21);

        ReviewDraft draft = f.get();

        assertThat(draft.head()).isEqualTo(f.sha("head2"));
        // W1 moved two lines down, W2's lines changed so it can't be placed
        assertThat(draft.comments()).singleElement().satisfies(c -> {
            assertThat(c.id()).isEqualTo("101-W1");
            assertThat(c.lines().toString()).isEqualTo("11");
        });
        assertThat(draft.body()).contains("## Other findings", "101-W2 - ");
    }

    @Test
    void aBinaryFileTakesNoComment() {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.findings.add("101-W1", FindingStatus.OPEN, java.util.List.of());
        f.finding("101-W2", FindingStatus.OPEN, "head", LOGO, 1, 1);

        assertThat(f.get().comments()).isEmpty();
    }

    @Test
    void fieldsKeepTheirMarkdownAndTheirContinuationLines() throws IOException {
        String text = Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace(
                        "- **What:** The subtract method does not validate for integer overflow.\n",
                        "- **What:** The `subtract` method does **not** validate for integer overflow.\n"
                                + "  It wraps silently:\n\n  ```java\n  int x = a - b;\n  ```\n");
        f.promoteText(text);
        f.initialFindings();

        String w1 = f.get().comments().getFirst().body();

        assertThat(w1)
                .isEqualTo("**101-W1 - Missing overflow protection in Calculator.subtract**\n\n"
                        + "The `subtract` method does **not** validate for integer overflow.\n"
                        + "  It wraps silently:\n\n  ```java\n  int x = a - b;\n  ```\n\n"
                        + "**Failure:** `subtract(Integer.MIN_VALUE, 1)` wraps to `Integer.MAX_VALUE` without "
                        + "detection, causing silent data corruption.");
    }

    @Test
    void withNoStoreTheFilesStatusesDecideWhatIsOpen() {
        f.promote("NO-ISSUE_pr_101_rereview.md");

        ReviewDraft draft = f.get();

        // W2 Open and W3 Regressed in the file, W1 is gone from the Findings section
        assertThat(draft.body()).contains("101-W2 - ", "101-W3 - ", "101-S2 - ").doesNotContain("101-W1 - ");
    }

    @Test
    void theAnchorAtTheDraftsHeadIsPreferred() {
        f.sync("head2");
        f.promote("NO-ISSUE_pr_101_review.md");
        // An older anchor first, lost at head2, then one at head2 itself
        f.findings.add(
                "101-W1",
                FindingStatus.OPEN,
                java.util.List.of(f.anchor("head", USER, 5, 21), f.anchor("head2", CALC, 11, 11)));

        assertThat(f.get().comments()).singleElement().satisfies(c -> {
            assertThat(c.path().value()).isEqualTo(CALC);
            assertThat(c.lines().toString()).isEqualTo("11");
        });
    }

    @Test
    void noMoreThanTwoHundredCommentsAreGeneratedAndTheRestGoInTheBody() {
        StringBuilder findings = new StringBuilder();
        for (int i = 1; i <= ReviewDrafts.COMMENTS_MAX + 1; i++) {
            findings.append("##### 101-W")
                    .append(i)
                    .append(" - Warning ")
                    .append(i)
                    .append("\n- **Where:** `x`\n- **Raised:** 2026-01-10 · **Status:** Open\n- **What:** w")
                    .append(i)
                    .append("\n- **Failure:** f\n- **Rule:** r\n\n");
            f.finding("101-W" + i, FindingStatus.OPEN, "head", CALC, 1 + i % 30, 1 + i % 30);
        }
        String text = "# PR #101 Review\n\n## Summary\n\nMany.\n\n## Findings\n\n#### Warnings (should fix)\n\n"
                + findings + "## Verdict\n\n**Approve.**\n";
        f.promoteText(text);

        ReviewDraft draft = f.get();

        assertThat(draft.comments()).hasSize(ReviewDrafts.COMMENTS_MAX);
        assertThat(draft.comments().getLast().id()).isEqualTo("101-W200");
        assertThat(draft.body()).contains("## Other findings", "101-W201 - Warning 201");
    }

    @Test
    void theEventFollowsTheVerdict() {
        assertThat(event("Approve")).isEqualTo(DraftEvent.APPROVE);
        assertThat(event("**Changes requested**")).isEqualTo(DraftEvent.REQUEST_CHANGES);
        assertThat(event("Request Changes")).isEqualTo(DraftEvent.REQUEST_CHANGES);
        assertThat(event("Needs Discussion")).isEqualTo(DraftEvent.COMMENT);
        assertThat(event("_fill in_")).isEqualTo(DraftEvent.COMMENT);
    }

    @Test
    void withNoVerdictInTheMetadataTheVerdictSectionDecides() throws IOException {
        String text = Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace("| Verdict | Approve |\n", "")
                .replace("**Approve.** The changes", "**Request changes.** The changes");
        f.promoteText(text);

        assertThat(f.get().event()).isEqualTo(DraftEvent.REQUEST_CHANGES);
    }

    @Test
    void withNoReviewFileTheDraftIsEmptyAndTheUsers() {
        ReviewDraft draft = f.get();

        assertThat(draft.body()).isEmpty();
        assertThat(draft.bodyOrigin()).isEqualTo(DraftOrigin.HUMAN);
        assertThat(draft.event()).isEqualTo(DraftEvent.COMMENT);
        assertThat(draft.comments()).isEmpty();
        assertThat(draft.generatedFrom()).isEmpty();
        assertThat(draft.head()).isEqualTo(f.sha("head"));
    }

    @Test
    void anEmptyFileGivesAnEmptyDraftGeneratedFromIt() {
        f.promoteText("");

        ReviewDraft draft = f.get();

        assertThat(draft.body()).isEmpty();
        assertThat(draft.comments()).isEmpty();
        assertThat(draft.event()).isEqualTo(DraftEvent.COMMENT);
        assertThat(draft.generatedFrom()).isPresent();
    }

    @Test
    void theDraftIsGeneratedOnceAndStoredWhileItsReviewStaysTheSame() {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        ReviewDraft first = f.get();
        f.clock.advance(java.time.Duration.ofHours(1));

        assertThat(f.get()).isEqualTo(first);
    }

    /**
     * Wave UXa review, UX5-2: the first read pinned whatever existed then, so a read before the review was promoted,
     * or a re-review since, left a stale draft that said nothing. A draft the user has not touched follows the review,
     * and one the user changed is kept and says the review changed.
     */
    @Test
    void anUntouchedDraftFollowsItsReviewAndATouchedOneSaysTheReviewChanged() {
        ReviewDraft early = f.get();
        assertThat(early.comments()).as("read before the review was promoted").isEmpty();

        byte[] review = f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        ReviewDraft generated = f.get();
        assertThat(generated.comments()).extracting(DraftComment::id).contains("101-W1");
        assertThat(generated.generatedFrom())
                .hasValueSatisfying(g -> assertThat(g.sha256()).isEqualTo(DraftFixture.sha256(review)));
        assertThat(generated.reviewChanged()).isFalse();
        assertThat(generated.version()).isGreaterThan(early.version());

        ReviewDraft touched = f.saved(new DraftInput(
                generated.pr(),
                generated.head(),
                generated.version(),
                generated.event(),
                generated.body() + "\n\nThanks!",
                generated.comments().stream().map(DraftFixture::input).toList()));
        byte[] rereview = f.promote("NO-ISSUE_pr_101_rereview.md");

        ReviewDraft kept = f.get();
        assertThat(kept.version()).isEqualTo(touched.version());
        assertThat(kept.body()).endsWith("Thanks!");
        assertThat(kept.reviewChanged())
                .as("the file is no longer the one it came from")
                .isTrue();
        assertThat(kept.generatedFrom())
                .hasValueSatisfying(g -> assertThat(g.sha256()).isNotEqualTo(DraftFixture.sha256(rereview)));
    }

    @Test
    void aPrNeverSyncedHasNoDraft() {
        assertThat(f.drafts.get(PrNumber.of(999))).isEmpty();
    }

    @Test
    void generatedTextIsCleanedOfControlCharactersAndCutAtTheLimit() throws IOException {
        String text = Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace("This PR adds a subtract", "This\u0007 PR adds a subtract‮")
                .replace(
                        "The subtract method does not validate for integer overflow.",
                        "x".repeat(ReviewDrafts.TEXT_MAX + 10));
        f.promoteText(text);
        f.initialFindings();

        ReviewDraft draft = f.get();

        assertThat(draft.body()).contains("This PR adds a subtract‮").doesNotContain("\u0007");
        String w1 = draft.comments().getFirst().body();
        assertThat(w1.codePointCount(0, w1.length())).isEqualTo(ReviewDrafts.TEXT_MAX);
        assertThat(w1).endsWith("(Cut at GitHub's limit.)");
    }

    private DraftEvent event(String verdict) {
        try {
            String text = Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                    .replace("| Verdict | Approve |", "| Verdict | " + verdict + " |");
            try (DraftFixture fresh = new DraftFixture()) {
                fresh.promoteText(text);
                return fresh.get().event();
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The draft as text, compared with {@code <name>.golden.txt}. Keys are random, so only their presence shows. */
    private static void golden(String name, ReviewDraft draft) throws IOException {
        StringBuilder out = new StringBuilder();
        out.append("event: ").append(draft.event()).append('\n');
        out.append("version: ").append(draft.version()).append('\n');
        out.append("outdated: ").append(draft.outdated()).append('\n');
        out.append("generated: ").append(draft.generatedFrom().isPresent()).append('\n');
        out.append("=== body (").append(draft.bodyOrigin()).append(")\n");
        out.append(draft.body()).append('\n');
        for (DraftComment c : draft.comments()) {
            out.append("=== comment ")
                    .append(c.id())
                    .append(" (")
                    .append(c.origin())
                    .append(") ")
                    .append(c.path())
                    .append(' ')
                    .append(c.side())
                    .append(' ')
                    .append(c.lines())
                    .append(c.finding().isPresent() ? " tied" : " free")
                    .append(c.posted() ? " posted" : "")
                    .append('\n');
            out.append(c.body()).append('\n');
        }
        Path file = GOLDENS.resolve(name + ".golden.txt");
        if ("true".equals(System.getenv("SKEPTIC_GOLDENS_UPDATE"))) {
            Files.createDirectories(GOLDENS);
            Files.writeString(file, out.toString(), StandardCharsets.UTF_8);
        }
        assertThat(out.toString()).isEqualTo(Files.readString(file, StandardCharsets.UTF_8));
    }
}
