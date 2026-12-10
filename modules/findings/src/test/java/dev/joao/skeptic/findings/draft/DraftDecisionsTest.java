package dev.joao.skeptic.findings.draft;

import static dev.joao.skeptic.findings.draft.DraftFixture.input;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditPayload;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Wave UXa review, UX5-4, UX5-5, UX5-8 and the smaller UX-5 items: the draft takes pending human-pass decisions into
 * account, a finding id the file has twice gives one comment, the event follows the queue's verdict rule, what a save
 * answers is what the next read gives, and a posted comment whose text a regenerate rewrote is no longer ticked.
 */
class DraftDecisionsTest {
    private final DraftFixture f = new DraftFixture();

    @AfterEach
    void close() {
        f.close();
    }

    private static Optional<DraftComment> byId(ReviewDraft draft, String id) {
        return draft.comments().stream().filter(c -> c.id().equals(id)).findFirst();
    }

    @Test
    void aFindingVoidedPendingAnExportIsLeftOutOfTheDraft() {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        f.pendingEdit("101-W1", new EditPayload.VoidFinding("a false positive"));

        ReviewDraft draft = f.get();

        assertThat(byId(draft, "101-W1")).isEmpty();
        assertThat(draft.body()).doesNotContain("101-W1 -");
        assertThat(byId(draft, "101-W2")).isPresent();
    }

    /**
     * Wave UXb review, F25-2: "untouched" compared only the file's bytes and the head, so a decision made after the
     * draft's first read never reached it, and a draft the user changed did not say regenerating would change it.
     */
    @Test
    void aDecisionMadeAfterTheFirstReadReachesAnUntouchedDraft() {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        ReviewDraft first = f.get();
        assertThat(byId(first, "101-W1")).isPresent();

        f.pendingEdit("101-W1", new EditPayload.VoidFinding("a false positive"));
        ReviewDraft after = f.get();

        assertThat(byId(after, "101-W1")).isEmpty();
        assertThat(after.version()).isGreaterThan(first.version());
        assertThat(after.reviewChanged()).isFalse();
        assertThat(f.get()).as("generated once for the decision").isEqualTo(after);
    }

    @Test
    void aDecisionMadeAfterTheUserChangedTheDraftSaysTheReviewChanged() {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        ReviewDraft generated = f.get();
        ReviewDraft touched = f.saved(new DraftInput(
                generated.pr(),
                generated.head(),
                generated.version(),
                generated.event(),
                generated.body() + "\n\nThanks!",
                generated.comments().stream().map(DraftFixture::input).toList()));
        assertThat(touched.reviewChanged()).isFalse();

        f.pendingEdit("101-W1", new EditPayload.VoidFinding("a false positive"));
        ReviewDraft kept = f.get();

        assertThat(kept.version()).isEqualTo(touched.version());
        assertThat(byId(kept, "101-W1")).as("the user's draft is kept").isPresent();
        assertThat(kept.reviewChanged()).isTrue();
    }

    @Test
    void aPendingSeverityOrTextEditIsAppliedToTheDraft() {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        f.pendingEdit("101-W2", new EditPayload.SeverityChange(Severity.WARNING, Severity.SUGGESTION));
        f.pendingEdit("101-S1", new EditPayload.SeverityChange(Severity.SUGGESTION, Severity.BLOCKER));
        f.pendingEdit(
                "101-W1",
                new EditPayload.Text(
                        Optional.of("Overflow in subtract"),
                        Optional.empty(),
                        Optional.of("The user's own words."),
                        Optional.empty(),
                        Optional.empty()));

        ReviewDraft draft = f.get();

        assertThat(byId(draft, "101-W2")).as("now a suggestion, in the body").isEmpty();
        assertThat(draft.body()).contains("**101-W2 - ");
        assertThat(byId(draft, "101-S1")).as("now a blocker, a line comment").isPresent();
        assertThat(byId(draft, "101-W1"))
                .hasValueSatisfying(c -> assertThat(c.body())
                        .startsWith("**101-W1 - Overflow in subtract**")
                        .contains("The user's own words.")
                        .contains("**Failure:**"));
    }

    @Test
    void aFindingIdTheFileHasTwiceIsOneCommentAndTheDraftSavesAsRead() throws IOException {
        String text = Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"));
        int start = text.indexOf("##### 101-W1");
        int end = text.indexOf("##### 101-W2");
        f.promoteText(text.substring(0, end) + text.substring(start, end) + text.substring(end));
        f.initialFindings();

        ReviewDraft draft = f.get();

        assertThat(draft.comments().stream().filter(c -> c.id().equals("101-W1")))
                .hasSize(1);
        assertThat(f.drafts.save(input(draft))).isInstanceOf(SaveResult.Saved.class);
    }

    @Test
    void theEventIsTheVerdictWordAloneAsTheQueueReadsIt() throws IOException {
        String text = Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace("| Verdict | Approve |", "| Verdict | Approve once 101-W1 is fixed |");
        f.promoteText(text);

        assertThat(f.get().event()).isEqualTo(DraftEvent.COMMENT);
    }

    @Test
    void aLoneSurrogateIsStoredAsTheSaveAnswers() {
        ReviewDraft draft = f.get();

        SaveResult result = f.drafts.save(
                new DraftInput(draft.pr(), draft.head(), draft.version(), draft.event(), "a\uD83Db", List.of()));

        assertThat(result).isInstanceOfSatisfying(SaveResult.Saved.class, s -> {
            assertThat(s.draft().body()).isEqualTo("a�b");
            assertThat(f.get().body()).isEqualTo(s.draft().body());
        });
    }

    @Test
    void aPostedCommentWhoseTextARegenerateRewroteIsNoLongerTicked() throws IOException {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        ReviewDraft draft = f.get();
        List<DraftInput.Comment> posted = input(draft).comments().stream()
                .map(c -> new DraftInput.Comment(c.id(), c.finding(), c.path(), c.side(), c.lines(), c.body(), true))
                .toList();
        ReviewDraft ticked =
                f.saved(new DraftInput(draft.pr(), draft.head(), draft.version(), draft.event(), draft.body(), posted));
        f.promoteText(Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace("does not validate for integer overflow.", "never validates for integer overflow."));

        Regeneration result = f.drafts.regenerate(DraftFixture.PR, ticked.version());

        assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            assertThat(byId(r.draft(), "101-W1"))
                    .hasValueSatisfying(c -> assertThat(c.posted()).isFalse());
            assertThat(byId(r.draft(), "101-W2"))
                    .hasValueSatisfying(c -> assertThat(c.posted()).isTrue());
        });
    }

    /**
     * UX5-3: an edited body kept every word a re-review changed in the summary out of sight. The agent's new body is
     * served beside the user's.
     */
    @Test
    void anEditedBodyIsServedWithTheAgentsNewBodyBesideIt() throws IOException {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
        ReviewDraft draft = f.get();
        ReviewDraft edited = f.saved(new DraftInput(
                draft.pr(),
                draft.head(),
                draft.version(),
                draft.event(),
                draft.body() + "\n\nThanks!",
                input(draft).comments()));
        assertThat(edited.generatedBody()).contains(draft.body());
        f.promoteText(Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace("This PR adds a subtract", "This PR now adds a subtract"));

        Regeneration result = f.drafts.regenerate(DraftFixture.PR, edited.version());

        assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            assertThat(r.changed()).contains("body");
            assertThat(r.kept()).containsExactly("body");
            assertThat(r.draft().body()).endsWith("Thanks!");
            assertThat(r.draft().generatedBody())
                    .hasValueSatisfying(b -> assertThat(b).contains("This PR now adds a subtract"));
            assertThat(r.draft().reviewChanged()).isFalse();
        });
    }
}
