package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.HintKind;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Validation and storage rules every {@link SubmissionSink} and {@link FindingQuery} pair must follow
 * (DESIGN §8.2). The PR changes line 3 of {@code Svc.java}, and line 1 is unchanged.
 */
public abstract class SubmissionSinkContract {
    /** A sink and query over the same store. */
    public record Findings(SubmissionSink sink, FindingQuery query) {}

    /** An empty store whose submissions are validated against {@code git} and {@code diffs}. */
    protected abstract Findings create(GitObjects git, DiffSource diffs);

    /**
     * Does to {@code key} what a review's merge does: the finding is in the promoted review file, {@code OPEN}. A store
     * that can't is skipped by the tests that need it.
     */
    protected void merge(Findings store, FindingKey key) {
        org.junit.jupiter.api.Assumptions.abort("this store can't mark a finding merged");
    }

    /**
     * Does to the draft {@code key} what a user's edit does: it now has a pending edit (an accept, a retitle or a new
     * severity), which makes it the user's (F16-1, N19-1). {@link InMemoryFindings} does it itself, another store that
     * can't is skipped by the tests that need it.
     */
    protected void userEdits(Findings store, FindingKey key) {
        if (store.sink() instanceof InMemoryFindings fake) {
            fake.userEdits(key);
            return;
        }
        org.junit.jupiter.api.Assumptions.abort("this store can't give a draft a pending edit");
    }

    @Test
    void aDraftWithAPendingEditOutlivesItsJobsDiscard() {
        SubmissionResult draft =
                findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(3, "  long b;")));
        FindingKey key = FindingKey.of(((SubmissionResult.Accepted) draft).key());
        userEdits(findings, key);

        assertThat(findings.sink().discardDrafts(scope.job())).isZero();

        assertThat(findings.query().finding(key)).isPresent();
    }

    @Test
    void anotherJobsSubmissionNeverTakesADraftWithAPendingEdit() {
        SubmissionResult draft =
                findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(3, "  long b;")));
        FindingKey kept = FindingKey.of(((SubmissionResult.Accepted) draft).key());
        userEdits(findings, kept);
        findings.sink().discardDrafts(scope.job());
        ReviewScope next =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of());
        FindingSubmission theNextReviews = new FindingSubmission(
                W1,
                W1.letter(),
                "the next review's",
                Introduced.PRE_EXISTING,
                List.of(primary(1, "class Svc {")),
                List.of());

        SubmissionResult result = findings.sink().submitFinding(next, theNextReviews);

        assertThat(result).isInstanceOf(SubmissionResult.Accepted.class);
        FindingKey fresh = FindingKey.of(((SubmissionResult.Accepted) result).key());
        assertThat(fresh).isNotEqualTo(kept);
        FindingView usersDraft = findings.query().finding(kept).orElseThrow();
        assertThat(usersDraft.title()).isEqualTo("b overflows");
        assertThat(usersDraft.fileId()).as("it gave up the id").isEmpty();
        assertThat(findings.query().finding(fresh).orElseThrow().fileId()).contains(W1);
    }

    static final PrNumber PR = PrNumber.of(101);
    static final RepoPath SVC = RepoPath.of("Svc.java");
    static final FindingFileId W1 = new FindingFileId(PR, Severity.WARNING, 1);
    static final FindingFileId B1 = new FindingFileId(PR, Severity.BLOCKER, 1);

    protected Findings findings;
    protected ReviewScope scope;

    @BeforeEach
    void setUp() {
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("base", List.of(), Map.of("Svc.java", "class Svc {\n  int a;\n  int b;\n}\n"))
                .change("head", "base", Map.of("Svc.java", "class Svc {\n  int a;\n  long b;\n}\n"))
                .build());
        findings = create(git, git);
        scope = new ReviewScope(
                JobId.of("01J00000000000000000000000"), PR, git.sha("base"), git.sha("head"), Set.of(B1));
    }

    static AnchorInput primary(int line, String quoted) {
        return new AnchorInput(Side.HEAD, SVC, LineRange.line(line), quoted, AnchorRole.PRIMARY);
    }

    static FindingSubmission finding(FindingFileId id, Introduced introduced, AnchorInput... anchors) {
        return new FindingSubmission(
                id,
                id.letter(),
                "b overflows",
                introduced,
                List.of(anchors),
                List.of(new FlowStep(Optional.empty(), Optional.of(SVC), OptionalInt.of(3), "here", false)));
    }

    private static List<String> errors(SubmissionResult r) {
        assertThat(r).isInstanceOf(SubmissionResult.Rejected.class);
        return ((SubmissionResult.Rejected) r).errors();
    }

    @Test
    void acceptsAValidFindingAndStoresIt() {
        SubmissionResult r =
                findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(3, "  long b;")));
        assertThat(r).isInstanceOf(SubmissionResult.Accepted.class);
        FindingKey key = FindingKey.of(((SubmissionResult.Accepted) r).key());
        FindingView view = findings.query().finding(key).orElseThrow();
        assertThat(view.fileId()).contains(W1);
        assertThat(view.origin()).isEqualTo(FindingOrigin.SUBMISSION);
        assertThat(view.status()).isEqualTo(FindingStatus.DRAFT);
        assertThat(view.anchors()).singleElement().satisfies(a -> {
            assertThat(a.commit()).isEqualTo(scope.head());
            assertThat(a.lines()).isEqualTo(LineRange.line(3));
        });
        assertThat(view.flow()).hasSize(1);
        assertThat(findings.query().findings(PR)).extracting(FindingView::key).containsExactly(key);
    }

    @Test
    void submissionsAreListedPerJobInFirstSubmissionOrderWithTheirLatestForm() {
        FindingSubmission w1 = finding(W1, Introduced.INTRODUCED, primary(3, "  long b;"));
        FindingSubmission b1 = finding(B1, Introduced.PRE_EXISTING, primary(1, "class Svc {"));
        FindingSubmission w1Again = new FindingSubmission(
                W1, Severity.WARNING, "renamed", Introduced.INTRODUCED, List.of(primary(3, "  long b;")), List.of());
        ReviewScope other =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of());
        findings.sink().submitFinding(scope, w1);
        findings.sink().submitFinding(scope, b1);
        findings.sink().submitFinding(scope, w1Again);
        findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(1, "wrong text")));

        assertThat(findings.query().submissions(scope.job())).containsExactly(w1Again, b1);
        assertThat(findings.query().submissions(other.job())).isEmpty();
        assertThat(findings.query().findings(PR)).hasSize(2);
    }

    @Test
    void resubmittingTheSameIdReplacesIt() {
        findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(3, "  long b;")));
        findings.sink()
                .submitFinding(
                        scope,
                        new FindingSubmission(
                                W1,
                                Severity.WARNING,
                                "renamed",
                                Introduced.INTRODUCED,
                                List.of(primary(3, "  long b;")),
                                List.of()));
        assertThat(findings.query().findings(PR)).extracting(FindingView::title).containsExactly("renamed");
    }

    @Test
    void aSubmissionNeverChangesAFindingAReviewMerged() {
        SubmissionResult first =
                findings.sink().submitFinding(scope, finding(B1, Introduced.PRE_EXISTING, primary(1, "class Svc {")));
        FindingKey key = FindingKey.of(((SubmissionResult.Accepted) first).key());
        merge(findings, key);
        FindingView merged = findings.query().finding(key).orElseThrow();
        ReviewScope rereview =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of(B1));
        FindingSubmission changed = new FindingSubmission(
                B1, Severity.BLOCKER, "rewritten", Introduced.INTRODUCED, List.of(primary(3, "  long b;")), List.of());

        assertThat(findings.sink().submitFinding(rereview, changed))
                .isEqualTo(new SubmissionResult.Accepted(key.value()));

        assertThat(findings.query().finding(key)).contains(merged);
        assertThat(findings.query().submissions(rereview.job())).containsExactly(changed);
    }

    @Test
    void aJobThatEndsWithoutPromotingLeavesNoDraftButItsSubmissionsStayRecorded() {
        FindingSubmission w1 = finding(W1, Introduced.INTRODUCED, primary(3, "  long b;"));
        FindingSubmission b1 = finding(B1, Introduced.PRE_EXISTING, primary(1, "class Svc {"));
        findings.sink().submitFinding(scope, w1);
        ReviewScope other =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of());
        FindingFileId w2 = new FindingFileId(PR, Severity.WARNING, 2);
        SubmissionResult othersDraft =
                findings.sink().submitFinding(other, finding(w2, Introduced.INTRODUCED, primary(3, "  long b;")));

        assertThat(findings.sink().discardDrafts(scope.job())).isEqualTo(1);

        assertThat(findings.query().findings(PR))
                .as("only the other job's draft is left")
                .extracting(FindingView::key)
                .containsExactly(FindingKey.of(((SubmissionResult.Accepted) othersDraft).key()));
        assertThat(findings.query().submissions(scope.job())).containsExactly(w1);
        assertThat(findings.sink().discardDrafts(scope.job())).isZero();
        // The job submits again after the discard, as a resumed job would: its draft shows again
        findings.sink().submitFinding(scope, b1);
        assertThat(findings.query().findings(PR)).hasSize(2);
    }

    @Test
    void aDraftAnotherJobAlsoSubmittedStaysUntilThatJobDiscardsItToo() {
        // Wave M2a review, F11-2: job A is interrupted with a draft of W1, job B submits W1 too and ends for good
        FindingSubmission w1 = finding(W1, Introduced.INTRODUCED, primary(3, "  long b;"));
        SubmissionResult draft = findings.sink().submitFinding(scope, w1);
        ReviewScope other =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of());
        findings.sink().submitFinding(other, w1);

        assertThat(findings.sink().discardDrafts(other.job())).isZero();
        assertThat(findings.query().findings(PR))
                .as("A may still resume")
                .extracting(FindingView::key)
                .containsExactly(FindingKey.of(((SubmissionResult.Accepted) draft).key()));

        assertThat(findings.sink().discardDrafts(scope.job())).isEqualTo(1);
        assertThat(findings.query().findings(PR)).isEmpty();
    }

    @Test
    void aJobThatSubmitsAgainAfterItsDiscardHoldsItsDraftsAgain() {
        FindingSubmission w1 = finding(W1, Introduced.INTRODUCED, primary(3, "  long b;"));
        ReviewScope other =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of());
        findings.sink().submitFinding(scope, w1);
        assertThat(findings.sink().discardDrafts(scope.job())).isEqualTo(1);
        // A resumed: it submits again, and B submits the same id and ends
        findings.sink().submitFinding(scope, w1);
        findings.sink().submitFinding(other, w1);

        assertThat(findings.sink().discardDrafts(other.job())).isZero();
        assertThat(findings.query().findings(PR)).hasSize(1);
    }

    @Test
    void discardingAJobsDraftsLeavesAFindingAReviewMerged() {
        SubmissionResult first =
                findings.sink().submitFinding(scope, finding(B1, Introduced.PRE_EXISTING, primary(1, "class Svc {")));
        FindingKey key = FindingKey.of(((SubmissionResult.Accepted) first).key());
        merge(findings, key);
        FindingView merged = findings.query().finding(key).orElseThrow();
        ReviewScope rereview =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of(B1));
        findings.sink().submitFinding(rereview, finding(B1, Introduced.INTRODUCED, primary(3, "  long b;")));

        assertThat(findings.sink().discardDrafts(rereview.job())).isZero();
        assertThat(findings.sink().discardDrafts(scope.job())).isZero();

        assertThat(findings.query().finding(key)).contains(merged);
    }

    @Test
    void aJobMaySubmitAtMostTheCapOfFindingIdsAndHints() {
        for (int n = 1; n <= SubmissionSink.MAX_FINDINGS_PER_JOB; n++) {
            assertThat(findings.sink()
                            .submitFinding(
                                    scope,
                                    finding(
                                            new FindingFileId(PR, Severity.WARNING, n),
                                            Introduced.INTRODUCED,
                                            primary(3, "  long b;"))))
                    .isInstanceOf(SubmissionResult.Accepted.class);
        }
        FindingFileId over = new FindingFileId(PR, Severity.WARNING, SubmissionSink.MAX_FINDINGS_PER_JOB + 1);
        assertThat(errors(findings.sink()
                        .submitFinding(scope, finding(over, Introduced.INTRODUCED, primary(3, "  long b;")))))
                .singleElement()
                .asString()
                .contains("findings");
        assertThat(findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(3, "  long b;"))))
                .isInstanceOf(SubmissionResult.Accepted.class);

        HintSubmission hint = new HintSubmission(HintKind.QUESTION, Optional.empty(), Optional.empty(), "why?");
        for (int i = 0; i < SubmissionSink.MAX_HINTS_PER_JOB; i++) {
            assertThat(findings.sink().submitHint(scope, hint)).isInstanceOf(SubmissionResult.Accepted.class);
        }
        assertThat(errors(findings.sink().submitHint(scope, hint)))
                .singleElement()
                .asString()
                .contains("hints");
    }

    @Test
    void ordersBySeverity() {
        findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(3, "  long b;")));
        findings.sink()
                .submitFinding(
                        scope,
                        finding(
                                new FindingFileId(PR, Severity.BLOCKER, 2),
                                Introduced.INTRODUCED,
                                primary(3, "  long b;")));
        assertThat(findings.query().findings(PR))
                .extracting(FindingView::severity)
                .containsExactly(Severity.BLOCKER, Severity.WARNING);
    }

    @Test
    void rejectsAnIdForAnotherPr() {
        var other = new FindingFileId(PrNumber.of(999), Severity.WARNING, 1);
        assertThat(errors(findings.sink()
                        .submitFinding(scope, finding(other, Introduced.INTRODUCED, primary(3, "  long b;")))))
                .anyMatch(e -> e.contains("999"));
    }

    @Test
    void rejectsQuotedTextThatDoesNotMatch() {
        assertThat(errors(findings.sink()
                        .submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(3, "  int b;")))))
                .anyMatch(e -> e.contains("quoted"));
    }

    @Test
    void rejectsLinesPastTheEndOfTheFile() {
        assertThat(errors(findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(40, "x")))))
                .isNotEmpty();
    }

    @Test
    void requiresExactlyOnePrimaryAnchor() {
        var related = new AnchorInput(Side.HEAD, SVC, LineRange.line(1), "class Svc {", AnchorRole.RELATED);
        assertThat(errors(findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, related))))
                .isNotEmpty();
    }

    @Test
    void primaryAnchorMustTouchTheDiffUnlessPreExisting() {
        assertThat(errors(findings.sink()
                        .submitFinding(scope, finding(W1, Introduced.INTRODUCED, primary(1, "class Svc {")))))
                .anyMatch(e -> e.contains("outside the diff"));
        assertThat(findings.sink()
                        .submitFinding(scope, finding(W1, Introduced.PRE_EXISTING, primary(1, "class Svc {"))))
                .isInstanceOf(SubmissionResult.Accepted.class);
    }

    @Test
    void baseAnchorsAreCheckedAtTheMergeBase() {
        var base = new AnchorInput(Side.BASE, SVC, LineRange.line(3), "  int b;", AnchorRole.PRIMARY);
        assertThat(findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, base)))
                .isInstanceOf(SubmissionResult.Accepted.class);
    }

    @Test
    void dispositionsMustReferToPreviousFindings() {
        assertThat(findings.sink()
                        .submitDisposition(
                                scope, new DispositionSubmission(B1, Disposition.FIXED, "Svc.java:3 now long")))
                .isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(errors(findings.sink()
                        .submitDisposition(scope, new DispositionSubmission(W1, Disposition.FIXED, "x"))))
                .isNotEmpty();
        assertThat(errors(
                        findings.sink().submitDisposition(scope, new DispositionSubmission(B1, Disposition.OPEN, " "))))
                .isNotEmpty();
    }

    @Test
    void hintsAreLimitedInLength() {
        assertThat(findings.sink()
                        .submitHint(
                                scope,
                                new HintSubmission(
                                        HintKind.RISK, Optional.empty(), Optional.empty(), "check overflow")))
                .isInstanceOf(SubmissionResult.Accepted.class);
        String tooLong = "x".repeat(HintSubmission.MAX_TEXT + 1);
        assertThat(errors(findings.sink()
                        .submitHint(
                                scope, new HintSubmission(HintKind.RISK, Optional.empty(), Optional.empty(), tooLong))))
                .isNotEmpty();
    }

    @Test
    void baseAnchorsOnNonLinearHistoryUseMergeBase() {
        // Non-linear: base tip has commit C, but merge-base is B
        // A -> B -> C (base tip, has different content)
        //       \-> D (head)
        InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
                .commit("A", List.of(), Map.of("Svc.java", "class Svc {\n  int x;\n}\n"))
                .commit("B", List.of("A"), Map.of("Svc.java", "class Svc {\n  int x;\n  int y;\n}\n"))
                .commit("C", List.of("B"), Map.of("Svc.java", "class Svc {\n  int x;\n  int z;\n}\n"))
                .commit("D", List.of("B"), Map.of("Svc.java", "class Svc {\n  int x;\n  long y;\n}\n"))
                .ref("refs/heads/main", "C")
                .build());
        Findings f = create(git, git);
        ReviewScope s =
                new ReviewScope(JobId.of("01J00000000000000000000000"), PR, git.sha("B"), git.sha("D"), Set.of());
        // Base anchor should check text at merge-base B, not base tip C
        var baseAnchor = new AnchorInput(Side.BASE, SVC, LineRange.line(3), "  int y;", AnchorRole.PRIMARY);
        assertThat(f.sink().submitFinding(s, finding(W1, Introduced.INTRODUCED, baseAnchor)))
                .isInstanceOf(SubmissionResult.Accepted.class);
    }

    @Test
    void quotedTextIsComparedExactly() {
        // With leading/trailing whitespace that must match exactly
        var anchor = primary(3, "  long b;  ");
        assertThat(errors(findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, anchor))))
                .anySatisfy(e -> assertThat(e).contains("does not match"));
        // Exact match succeeds
        var exactAnchor = primary(3, "  long b;");
        assertThat(findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, exactAnchor)))
                .isInstanceOf(SubmissionResult.Accepted.class);
    }

    @Test
    void quotedSha256HashesTextAtAnchor() {
        var anchor = primary(3, "  long b;");
        SubmissionResult r = findings.sink().submitFinding(scope, finding(W1, Introduced.INTRODUCED, anchor));
        assertThat(r).isInstanceOf(SubmissionResult.Accepted.class);
        FindingKey key = FindingKey.of(((SubmissionResult.Accepted) r).key());
        FindingView view = findings.query().finding(key).orElseThrow();
        // Hash should be of the text read at the anchor, not the submitted text
        String expectedHash = InMemoryFindings.sha256("  long b;");
        assertThat(view.anchors()).singleElement().satisfies(a -> {
            assertThat(a.quotedSha256()).isEqualTo(expectedHash);
        });
    }
}
