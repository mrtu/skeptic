package dev.joao.skeptic.findings.draft;

import static dev.joao.skeptic.findings.draft.DraftFixture.README;
import static dev.joao.skeptic.findings.draft.DraftFixture.comment;
import static dev.joao.skeptic.findings.draft.DraftFixture.input;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Side;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A draft for an older head is served as written and flagged, never moved silently. */
class DraftOutdatedTest {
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

    private static DraftComment byId(ReviewDraft draft, String id) {
        return draft.comments().stream()
                .filter(c -> c.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    /** The generated draft with a human comment on the README, which head2 leaves alone. */
    private ReviewDraft withReadmeComment() {
        ReviewDraft draft = f.get();
        List<DraftInput.Comment> comments = new ArrayList<>(input(draft).comments());
        comments.add(comment("mine-1", README, Side.HEAD, 1, 1, "Add a newline."));
        DraftInput in = input(draft);
        return f.saved(new DraftInput(in.pr(), in.head(), in.version(), in.event(), in.body(), comments));
    }

    @Test
    void aDraftAtTheLatestHeadIsNotOutdatedAndCarriesNoAnchorStates() {
        ReviewDraft draft = withReadmeComment();

        assertThat(draft.outdated()).isFalse();
        assertThat(draft.comments()).allMatch(c -> c.anchorState().isEmpty());
    }

    @Test
    void aNewerHeadFlagsTheDraftAndEachCommentsStateThere() {
        ReviewDraft before = withReadmeComment();

        f.sync("head2");
        ReviewDraft after = f.get();

        assertThat(after.outdated()).isTrue();
        assertThat(after.head()).isEqualTo(f.sha("head"));
        assertThat(after.version()).isEqualTo(before.version());
        // W1 moved two lines down, W2's lines changed, the README is as it was
        assertThat(byId(after, "101-W1").anchorState()).contains(DraftAnchorState.MOVED);
        assertThat(byId(after, "101-W2").anchorState()).contains(DraftAnchorState.LOST);
        assertThat(byId(after, "mine-1").anchorState()).contains(DraftAnchorState.UNCHANGED);
        // Never moved: the lines are still those at the draft's head
        assertThat(byId(after, "101-W1").lines())
                .isEqualTo(byId(before, "101-W1").lines());
        assertThat(byId(after, "101-W1").body())
                .isEqualTo(byId(before, "101-W1").body());
    }

    @Test
    void aBaseSideCommentIsCarriedFromTheMergeBase() {
        ReviewDraft draft = f.get();
        DraftInput in = input(draft);
        f.saved(new DraftInput(
                in.pr(),
                in.head(),
                in.version(),
                in.event(),
                in.body(),
                List.of(comment("gone", DraftFixture.OLD, Side.BASE, 2, 3, "Why delete this?"))));

        f.sync("head2");

        assertThat(byId(f.get(), "gone").anchorState()).contains(DraftAnchorState.UNCHANGED);
    }

    @Test
    void aSaveAtTheDraftsOwnHeadKeepsItThereAndOutdated() {
        withReadmeComment();
        f.sync("head2");
        ReviewDraft outdated = f.get();

        ReviewDraft saved = f.saved(input(outdated));

        assertThat(saved.head()).isEqualTo(f.sha("head"));
        assertThat(saved.outdated()).isTrue();
        assertThat(byId(saved, "101-W1").anchorState()).contains(DraftAnchorState.MOVED);
    }

    @Test
    void theUserMovesTheDraftToTheLatestHeadBySavingItThere() {
        withReadmeComment();
        f.sync("head2");
        ReviewDraft outdated = f.get();
        DraftComment w1 = byId(outdated, "101-W1");
        List<DraftInput.Comment> moved = List.of(
                new DraftInput.Comment(
                        w1.id(), w1.finding(), w1.path(), w1.side(), w1.lines().shift(2), w1.body(), false),
                input(byId(outdated, "mine-1")));

        SaveResult result = f.drafts.save(new DraftInput(
                outdated.pr(), f.sha("head2"), outdated.version(), outdated.event(), outdated.body(), moved));

        assertThat(result).isInstanceOfSatisfying(SaveResult.Saved.class, s -> {
            assertThat(s.draft().head()).isEqualTo(f.sha("head2"));
            assertThat(s.draft().outdated()).isFalse();
            assertThat(s.draft().version()).isEqualTo(outdated.version() + 1);
            assertThat(s.draft().comments()).allMatch(c -> c.anchorState().isEmpty());
            // Placed where the move carries it: still the agent's (wave UXa review, UX5-1)
            assertThat(byId(s.draft(), "101-W1").origin()).isEqualTo(DraftOrigin.AGENT);
            assertThat(s.draft().generatedFrom()).isEqualTo(outdated.generatedFrom());
        });
        assertThat(f.get().head()).isEqualTo(f.sha("head2"));
        assertThat(f.get().outdated()).isFalse();
    }

    /**
     * Wave UXa review, UX5-1: a draft sent back unchanged with the new head kept its old line numbers, now other lines.
     * The served draft says where each comment's lines are at the new head, a comment sent back at its old lines is
     * carried there and stays the agent's, and a move that would leave a comment whose lines are gone is refused.
     */
    @Test
    void aMoveCarriesCommentsSentAtTheirOldLinesAndRefusesOnesWhoseLinesAreGone() {
        ReviewDraft before = withReadmeComment();
        f.sync("head2");
        ReviewDraft outdated = f.get();
        assertThat(byId(outdated, "101-W1").latestLines())
                .contains(byId(before, "101-W1").lines().shift(2));
        assertThat(byId(outdated, "mine-1").latestLines())
                .contains(byId(before, "mine-1").lines());
        assertThat(byId(outdated, "101-W2").latestLines()).as("lost at head2").isEmpty();

        SaveResult refused = f.drafts.save(new DraftInput(
                outdated.pr(),
                f.sha("head2"),
                outdated.version(),
                outdated.event(),
                outdated.body(),
                input(outdated).comments()));
        assertThat(refused)
                .isInstanceOfSatisfying(
                        SaveResult.Invalid.class,
                        i -> assertThat(i.errors()).singleElement().asString().contains("101-W2"));

        List<DraftInput.Comment> withoutW2 = input(outdated).comments().stream()
                .filter(c -> !c.id().equals("101-W2"))
                .toList();
        SaveResult moved = f.drafts.save(new DraftInput(
                outdated.pr(), f.sha("head2"), outdated.version(), outdated.event(), outdated.body(), withoutW2));

        assertThat(moved).isInstanceOfSatisfying(SaveResult.Saved.class, s -> {
            assertThat(s.draft().head()).isEqualTo(f.sha("head2"));
            assertThat(byId(s.draft(), "101-W1").lines())
                    .isEqualTo(byId(before, "101-W1").lines().shift(2));
            assertThat(byId(s.draft(), "101-W1").origin()).isEqualTo(DraftOrigin.AGENT);
            assertThat(byId(s.draft(), "mine-1").lines())
                    .isEqualTo(byId(before, "mine-1").lines());
            assertThat(byId(s.draft(), "mine-1").origin()).isEqualTo(DraftOrigin.HUMAN);
        });
        // A save at the new head without a change keeps W1 the agent's
        ReviewDraft again = f.saved(input(f.get()));
        assertThat(byId(again, "101-W1").origin()).isEqualTo(DraftOrigin.AGENT);
    }

    @Test
    void aMoveIsCheckedAtTheNewHead() {
        withReadmeComment();
        f.sync("head2");
        ReviewDraft outdated = f.get();
        DraftComment w1 = byId(outdated, "101-W1");
        // Line 32 is past the end of Calculator.java at head (30 lines) and its last line at head2
        DraftInput.Comment past = new DraftInput.Comment(
                w1.id(), w1.finding(), w1.path(), w1.side(), w1.lines().shift(23), w1.body(), false);

        SaveResult atOld = f.drafts.save(new DraftInput(
                outdated.pr(), outdated.head(), outdated.version(), outdated.event(), "", List.of(past)));
        SaveResult atNew = f.drafts.save(
                new DraftInput(outdated.pr(), f.sha("head2"), outdated.version(), outdated.event(), "", List.of(past)));

        assertThat(atOld).isInstanceOf(SaveResult.Invalid.class);
        assertThat(atNew).isInstanceOf(SaveResult.Saved.class);
    }

    @Test
    void aHeadThatIsNeitherTheDraftsNorTheLatestIsRefused() {
        ReviewDraft draft = f.get();
        DraftInput in = input(draft);

        SaveResult other = f.drafts.save(
                new DraftInput(in.pr(), f.sha("base"), in.version(), in.event(), in.body(), in.comments()));
        SaveResult unknown = f.drafts.save(new DraftInput(
                in.pr(), CommitSha.of("0".repeat(40)), in.version(), in.event(), in.body(), in.comments()));

        assertThat(other)
                .isInstanceOfSatisfying(
                        SaveResult.Invalid.class,
                        i -> assertThat(i.errors()).singleElement().asString().contains("head"));
        assertThat(unknown).isInstanceOf(SaveResult.Invalid.class);
        assertThat(f.get()).isEqualTo(draft);
    }

    @Test
    void regenerateOfAnOutdatedDraftStaysAtItsHead() {
        ReviewDraft draft = f.get();
        f.sync("head2");

        Regeneration result = f.drafts.regenerate(DraftFixture.PR, draft.version());

        assertThat(result).isInstanceOfSatisfying(Regeneration.Regenerated.class, r -> {
            assertThat(r.draft().head()).isEqualTo(f.sha("head"));
            assertThat(r.draft().outdated()).isTrue();
            assertThat(byId(r.draft(), "101-W1").lines())
                    .isEqualTo(byId(draft, "101-W1").lines());
            assertThat(r.changed()).isEmpty();
        });
    }

    @Test
    void aDraftFirstReadAfterANewHeadIsGeneratedThere() {
        f.sync("head2");

        ReviewDraft draft = f.get();

        assertThat(draft.head()).isEqualTo(f.sha("head2"));
        assertThat(draft.outdated()).isFalse();
        assertThat(byId(draft, "101-W1").lines().start()).isEqualTo(11);
        assertThat(draft.comments()).extracting(DraftComment::anchorState).containsOnly(Optional.empty());
    }
}
