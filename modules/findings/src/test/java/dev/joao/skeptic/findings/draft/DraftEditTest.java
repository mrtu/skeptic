package dev.joao.skeptic.findings.draft;

import static dev.joao.skeptic.findings.draft.DraftFixture.CALC;
import static dev.joao.skeptic.findings.draft.DraftFixture.README;
import static dev.joao.skeptic.findings.draft.DraftFixture.USER;
import static dev.joao.skeptic.findings.draft.DraftFixture.comment;
import static dev.joao.skeptic.findings.draft.DraftFixture.input;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Saving and regenerating a draft: the user's text is never lost, and a stale version never overwrites. */
class DraftEditTest {
    private final DraftFixture f = new DraftFixture();

    @BeforeEach
    void review() {
        f.promote("NO-ISSUE_pr_101_review.md");
        f.initialFindings();
    }

    @AfterEach
    void close() {
        f.close();
    }

    private static DraftInput withBody(ReviewDraft draft, String body) {
        DraftInput in = input(draft);
        return new DraftInput(in.pr(), in.head(), in.version(), in.event(), body, in.comments());
    }

    private static DraftInput withComments(ReviewDraft draft, List<DraftInput.Comment> comments) {
        DraftInput in = input(draft);
        return new DraftInput(in.pr(), in.head(), in.version(), in.event(), in.body(), comments);
    }

    private static DraftInput withEvent(ReviewDraft draft, DraftEvent event) {
        DraftInput in = input(draft);
        return new DraftInput(in.pr(), in.head(), in.version(), event, in.body(), in.comments());
    }

    private static DraftInput.Comment rewritten(DraftComment c, String body) {
        return new DraftInput.Comment(c.id(), c.finding(), c.path(), c.side(), c.lines(), body, c.posted());
    }

    private static DraftComment byId(ReviewDraft draft, String id) {
        return draft.comments().stream()
                .filter(c -> c.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void savingTheDraftAsItIsKeepsTheAgentsOriginsAndBumpsTheVersion() {
        ReviewDraft draft = f.get();

        ReviewDraft saved = f.saved(input(draft));

        assertThat(saved.version()).isEqualTo(draft.version() + 1);
        assertThat(saved.bodyOrigin()).isEqualTo(DraftOrigin.AGENT);
        assertThat(saved.comments()).allMatch(c -> c.origin() == DraftOrigin.AGENT);
        assertThat(saved.generatedFrom()).isEqualTo(draft.generatedFrom());
        assertThat(f.get()).isEqualTo(saved);
    }

    @Test
    void changedTextIsEditedAndBackToTheGeneratedTextIsTheAgentsAgain() {
        ReviewDraft draft = f.get();

        ReviewDraft edited = f.saved(withBody(draft, draft.body() + "\n\nMy own words."));
        assertThat(edited.bodyOrigin()).isEqualTo(DraftOrigin.EDITED);

        ReviewDraft back = f.saved(withBody(edited, draft.body()));
        assertThat(back.bodyOrigin()).isEqualTo(DraftOrigin.AGENT);
    }

    @Test
    void anEditedCommentIsEditedAndAMovedOneToo() {
        ReviewDraft draft = f.get();
        DraftComment w1 = byId(draft, "101-W1");
        DraftComment w2 = byId(draft, "101-W2");

        ReviewDraft saved = f.saved(withComments(
                draft,
                List.of(
                        rewritten(w1, w1.body() + " Please use Math.subtractExact."),
                        new DraftInput.Comment(
                                w2.id(), w2.finding(), w2.path(), w2.side(), LineRange.of(5, 6), w2.body(), false))));

        assertThat(byId(saved, "101-W1").origin()).isEqualTo(DraftOrigin.EDITED);
        assertThat(byId(saved, "101-W2").origin()).isEqualTo(DraftOrigin.EDITED);
    }

    @Test
    void aCommentTheUserAddsIsTheirsEvenWhenItMatchesNothingGenerated() {
        ReviewDraft draft = f.get();
        List<DraftInput.Comment> comments = new ArrayList<>(input(draft).comments());
        comments.add(comment("mine-1", README, Side.HEAD, 1, 1, "Add a newline."));

        ReviewDraft saved = f.saved(withComments(draft, comments));

        DraftComment mine = byId(saved, "mine-1");
        assertThat(mine.origin()).isEqualTo(DraftOrigin.HUMAN);
        assertThat(mine.finding()).isEmpty();
        assertThat(saved.comments()).extracting(DraftComment::id).containsExactly("101-W1", "101-W2", "mine-1");
    }

    @Test
    void aSuggestionTheUserTicksBecomesTheirLineComment() {
        ReviewDraft draft = f.get();
        var s1 = f.findings.findings(DraftFixture.PR).stream()
                .filter(v -> v.fileId().orElseThrow().toString().equals("101-S1"))
                .findFirst()
                .orElseThrow();
        List<DraftInput.Comment> comments = new ArrayList<>(input(draft).comments());
        comments.add(new DraftInput.Comment(
                "tick-s1",
                java.util.Optional.of(s1.key()),
                dev.joao.skeptic.core.model.RepoPath.of(USER),
                Side.HEAD,
                LineRange.of(5, 5),
                "**101-S1 - Consider using record for User class**",
                false));

        DraftComment ticked = byId(f.saved(withComments(draft, comments)), "tick-s1");

        assertThat(ticked.finding()).contains(s1.key());
        assertThat(ticked.origin()).isEqualTo(DraftOrigin.HUMAN);
    }

    @Test
    void postedIsTheUsersFlagAndChangesNoOrigin() {
        ReviewDraft draft = f.get();
        DraftComment w1 = byId(draft, "101-W1");
        List<DraftInput.Comment> comments = new ArrayList<>(input(draft).comments());
        comments.set(
                0, new DraftInput.Comment(w1.id(), w1.finding(), w1.path(), w1.side(), w1.lines(), w1.body(), true));

        ReviewDraft saved = f.saved(withComments(draft, comments));

        assertThat(byId(saved, "101-W1").posted()).isTrue();
        assertThat(byId(saved, "101-W1").origin()).isEqualTo(DraftOrigin.AGENT);
        assertThat(byId(saved, "101-W2").posted()).isFalse();
    }

    @Test
    void aStaleVersionConflictsWithTheCurrentDraftAndStoresNothing() {
        ReviewDraft read = f.get();
        ReviewDraft first = f.saved(withBody(read, "first"));

        SaveResult second = f.drafts.save(withBody(read, "second"));

        assertThat(second).isEqualTo(new SaveResult.Conflict(first));
        assertThat(f.get().body()).isEqualTo("first");
    }

    @Test
    void aVersionFromTheFutureConflictsToo() {
        ReviewDraft read = f.get();
        DraftInput in = input(read);

        SaveResult result =
                f.drafts.save(new DraftInput(in.pr(), in.head(), in.version() + 5, in.event(), "x", in.comments()));

        assertThat(result).isInstanceOf(SaveResult.Conflict.class);
    }

    @Test
    void aPrNeverSyncedTakesNoSaveOrRegenerate() {
        ReviewDraft read = f.get();
        DraftInput in = input(read);

        assertThat(f.drafts.save(new DraftInput(PrNumber.of(999), in.head(), 0, in.event(), "", List.of())))
                .isEqualTo(new SaveResult.NotSynced());
        assertThat(f.drafts.regenerate(PrNumber.of(999), 0)).isEqualTo(new Regeneration.NotSynced());
    }

    @Test
    void aSaveBeforeAnyReadGeneratesFirstAndChecksAgainstThat() {
        // No GET: the first save still finds the generated version 0
        SaveResult result = f.drafts.save(
                new DraftInput(DraftFixture.PR, f.sha("head"), 0, DraftEvent.COMMENT, "Mine.", List.of()));

        assertThat(result).isInstanceOfSatisfying(SaveResult.Saved.class, s -> {
            assertThat(s.draft().version()).isEqualTo(1);
            assertThat(s.draft().bodyOrigin()).isEqualTo(DraftOrigin.EDITED);
            assertThat(s.draft().comments()).isEmpty();
        });
    }

    @Test
    void regenerateRebuildsTheAgentsPartsAndKeepsTheUsers() throws IOException {
        ReviewDraft draft = f.get();
        DraftComment w2 = byId(draft, "101-W2");
        List<DraftInput.Comment> comments = new ArrayList<>();
        comments.add(input(byId(draft, "101-W1")));
        comments.add(rewritten(w2, "My take on equals."));
        comments.add(comment("mine-1", README, Side.HEAD, 1, 1, "Add a newline."));
        ReviewDraft edited = f.saved(
                new DraftInput(draft.pr(), draft.head(), draft.version(), DraftEvent.COMMENT, draft.body(), comments));
        assertThat(edited.event()).isEqualTo(DraftEvent.COMMENT);

        // The review file changes: new summary, W1 and W2 reworded, verdict asks for changes
        String text = Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace("This PR adds a subtract", "This PR now adds a subtract")
                .replace("does not validate for integer overflow.", "never validates for integer overflow.")
                .replace("does not override equals() and hashCode().", "overrides neither equals() nor hashCode().");
        f.promoteText(text);

        Regeneration result = f.drafts.regenerate(DraftFixture.PR, edited.version());

        assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            ReviewDraft d = r.draft();
            // W2's agent text changed too, under the user's edit: said, and kept (wave UXa review, UX5-3)
            assertThat(r.changed()).containsExactly("body", "101-W1", "101-W2");
            assertThat(r.kept()).containsExactly("101-W2");
            assertThat(d.version()).isEqualTo(edited.version() + 1);
            assertThat(d.body()).contains("This PR now adds a subtract");
            assertThat(d.bodyOrigin()).isEqualTo(DraftOrigin.AGENT);
            // The user chose COMMENT over the generated APPROVE: kept
            assertThat(d.event()).isEqualTo(DraftEvent.COMMENT);
            assertThat(byId(d, "101-W1").body()).contains("never validates");
            assertThat(byId(d, "101-W1").origin()).isEqualTo(DraftOrigin.AGENT);
            assertThat(byId(d, "101-W2").body()).isEqualTo("My take on equals.");
            assertThat(byId(d, "101-W2").origin()).isEqualTo(DraftOrigin.EDITED);
            assertThat(byId(d, "mine-1").origin()).isEqualTo(DraftOrigin.HUMAN);
            assertThat(d.generatedFrom().orElseThrow().sha256())
                    .isEqualTo(DraftFixture.sha256(text))
                    .isNotEqualTo(draft.generatedFrom().orElseThrow().sha256());
        });
        // The edited body stays across a later regenerate
        ReviewDraft now = f.get();
        ReviewDraft mine = f.saved(withBody(now, "All mine."));
        Regeneration again = f.drafts.regenerate(DraftFixture.PR, mine.version());
        assertThat(again).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            assertThat(r.draft().body()).isEqualTo("All mine.");
            assertThat(r.draft().bodyOrigin()).isEqualTo(DraftOrigin.EDITED);
            assertThat(r.changed()).isEmpty();
        });
    }

    @Test
    void regenerateFollowsANewVerdictWhileTheEventIsTheAgents() throws IOException {
        ReviewDraft draft = f.get();
        f.promoteText(Files.readString(DraftFixture.REVIEW_FILES.resolve("NO-ISSUE_pr_101_review.md"))
                .replace("| Verdict | Approve |", "| Verdict | Request Changes |"));

        Regeneration result = f.drafts.regenerate(DraftFixture.PR, draft.version());

        assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            assertThat(r.draft().event()).isEqualTo(DraftEvent.REQUEST_CHANGES);
            assertThat(r.changed()).containsExactly("event");
        });
    }

    @Test
    void regenerateDropsTheAgentsCommentOfAFixedFindingAndAddsANewOne() {
        ReviewDraft draft = f.get();
        f.promote("NO-ISSUE_pr_101_rereview.md");
        f.findings.status("101-W1", FindingStatus.FIXED);
        f.finding("101-W3", FindingStatus.REGRESSED, "head", CALC, 17, 17);

        Regeneration result = f.drafts.regenerate(DraftFixture.PR, draft.version());

        assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            assertThat(r.draft().comments()).extracting(DraftComment::id).containsExactly("101-W2", "101-W3");
            assertThat(r.changed()).contains("body", "101-W1", "101-W3").doesNotContain("101-W2");
        });
    }

    @Test
    void aGeneratedCommentTheUserDeletedStaysDeleted() {
        ReviewDraft draft = f.get();
        ReviewDraft without = f.saved(withComments(draft, List.of(input(byId(draft, "101-W2")))));

        Regeneration result = f.drafts.regenerate(DraftFixture.PR, without.version());

        assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            assertThat(r.draft().comments()).extracting(DraftComment::id).containsExactly("101-W2");
            assertThat(r.changed()).isEmpty();
        });
    }

    @Test
    void regenerateFillsADraftThatStartedWithNoReview() {
        f.reviewFiles.clear();
        try (DraftFixture empty = new DraftFixture()) {
            ReviewDraft draft = empty.get();
            assertThat(draft.generatedFrom()).isEmpty();
            empty.promote("NO-ISSUE_pr_101_review.md");
            empty.finding("101-W1", FindingStatus.OPEN, "head", CALC, 9, 9);

            Regeneration result = empty.drafts.regenerate(DraftFixture.PR, draft.version());

            assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
                assertThat(r.draft().bodyOrigin()).isEqualTo(DraftOrigin.AGENT);
                assertThat(r.draft().body()).startsWith("## Summary");
                assertThat(r.draft().event()).isEqualTo(DraftEvent.APPROVE);
                assertThat(r.draft().comments()).extracting(DraftComment::id).containsExactly("101-W1");
                assertThat(r.changed()).containsExactly("body", "event", "101-W1");
            });
        }
    }

    @Test
    void aBodyTheUserWroteOnAnEmptyDraftIsTheirsAndRegenerateKeepsIt() {
        try (DraftFixture empty = new DraftFixture()) {
            ReviewDraft draft = empty.get();
            ReviewDraft mine = empty.saved(withBody(draft, "Written before any review."));
            assertThat(mine.bodyOrigin()).isEqualTo(DraftOrigin.HUMAN);
            empty.promote("NO-ISSUE_pr_101_review.md");

            Regeneration result = empty.drafts.regenerate(DraftFixture.PR, mine.version());

            assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
                assertThat(r.draft().body()).isEqualTo("Written before any review.");
                assertThat(r.draft().bodyOrigin()).isEqualTo(DraftOrigin.HUMAN);
            });
        }
    }

    @Test
    void regenerateWithAStaleVersionConflictsAndWithNoReviewRefuses() {
        ReviewDraft read = f.get();
        ReviewDraft saved = f.saved(withBody(read, "newer"));

        assertThat(f.drafts.regenerate(DraftFixture.PR, read.version())).isEqualTo(new Regeneration.Conflict(saved));

        f.reviewFiles.clear();
        assertThat(f.drafts.regenerate(DraftFixture.PR, saved.version())).isEqualTo(new Regeneration.NoReview());
        assertThat(f.get()).isEqualTo(saved);
    }

    @Test
    void concurrentSavesOfOneVersionStoreExactlyOne() throws Exception {
        ReviewDraft read = f.get();
        List<SaveResult> results = Stream.of("a", "b", "c", "d")
                .parallel()
                .map(body -> f.drafts.save(withBody(read, body)))
                .toList();

        assertThat(results).filteredOn(SaveResult.Saved.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(SaveResult.Conflict.class::isInstance).hasSize(3);
        assertThat(f.get().version()).isEqualTo(read.version() + 1);
    }

    @Test
    void regenerateAddsNoCommentPastGitHubsLimit() {
        try (DraftFixture empty = new DraftFixture()) {
            ReviewDraft draft = empty.get();
            List<DraftInput.Comment> full = java.util.stream.IntStream.range(0, ReviewDrafts.COMMENTS_MAX)
                    .mapToObj(i -> comment("c" + i, CALC, Side.HEAD, 1 + i % 30, 1 + i % 30, "mine " + i))
                    .toList();
            ReviewDraft mine = empty.saved(withComments(draft, full));
            empty.promote("NO-ISSUE_pr_101_review.md");
            empty.finding("101-W1", FindingStatus.OPEN, "head", CALC, 9, 9);

            Regeneration result = empty.drafts.regenerate(DraftFixture.PR, mine.version());

            assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
                assertThat(r.draft().comments()).hasSize(ReviewDrafts.COMMENTS_MAX);
                assertThat(r.changed()).doesNotContain("101-W1");
            });
        }
    }
}
