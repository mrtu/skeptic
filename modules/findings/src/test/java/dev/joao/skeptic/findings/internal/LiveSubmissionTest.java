package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.HintKind;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.store.TestDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The Fable review of wave 3: a live {@code submit_finding} never changes a finding a review already merged (F5-1),
 * git is read outside the store's transaction through a cached diff (F5-2), and the per-job caps are counted in the
 * store (F3-5).
 */
class LiveSubmissionTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final RepoPath SVC = RepoPath.of("Svc.java");
    private static final FindingFileId B1 = new FindingFileId(PR, Severity.BLOCKER, 1);
    private static final FindingFileId W1 = new FindingFileId(PR, Severity.WARNING, 1);

    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final InMemoryGit repo = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("Svc.java", "class Svc {\n  int a;\n  int b;\n}\n"))
            .change("head", "base", Map.of("Svc.java", "class Svc {\n  int a;\n  long b;\n}\n"))
            .build());
    private final List<String> gitCalls = new CopyOnWriteArrayList<>();
    private final Watched git = new Watched(repo, gitCalls);
    private final UlidGenerator ids = new UlidGenerator(new MutableClock());
    private final FindingsModule.Store store = FindingsModule.store(db.dataSource(), git, git, ids);
    private final FindingMerger merger = FindingsModule.merger(db.dataSource(), ids);
    private final ReviewScope first = scope("01J00000000000000000000000", Set.of());
    private final ReviewScope rereview = scope("01J00000000000000000000001", Set.of(B1));

    @AfterEach
    void tearDown() {
        db.close();
    }

    private ReviewScope scope(String job, Set<FindingFileId> previous) {
        return new ReviewScope(JobId.of(job), PR, repo.sha("base"), repo.sha("head"), previous);
    }

    /** The promoted state of the first review: B1, pre-existing, anchored on line 1, merged with the file. */
    private FindingView promotedB1() {
        accept(first, submission(B1, "the first title", Introduced.PRE_EXISTING, 1, "class Svc {"));
        merger.mergeAndPersist(PR, file(B1), first.job());
        return only(B1);
    }

    @Test
    void aReReviewsSubmissionOfAPromotedFindingChangesNothingUntilItsOwnFileIsMerged() {
        FindingView promoted = promotedB1();
        assertThat(promoted.status()).isEqualTo(FindingStatus.OPEN);
        assertThat(promoted.origin()).isEqualTo(FindingOrigin.FILE);

        // The agent of the re-review submits B1 with a new title, introduction, anchor and flow
        FindingSubmission changed = submission(B1, "a rewritten title", Introduced.INTRODUCED, 3, "  long b;");
        SubmissionResult result = store.submissions().submitFinding(rereview, changed);

        // The job is then cancelled, ends needs-attention or hits a promotion conflict: nothing merges
        assertThat(result)
                .isEqualTo(new SubmissionResult.Accepted(promoted.key().value()));
        assertThat(only(B1)).isEqualTo(promoted);
        assertThat(store.query().submissions(rereview.job())).containsExactly(changed);

        // Only once the re-review's file is promoted does its merge apply the submission
        merger.mergeAndPersist(PR, file(B1), rereview.job());

        FindingView merged = only(B1);
        assertThat(merged.key()).isEqualTo(promoted.key());
        assertThat(merged.title()).as("the file's text wins").isEqualTo("from the file");
        assertThat(merged.introduced()).contains(Introduced.INTRODUCED);
        assertThat(merged.anchors()).singleElement().satisfies(a -> {
            assertThat(a.lines()).isEqualTo(LineRange.line(3));
            assertThat(a.commit()).isEqualTo(repo.sha("head"));
            assertThat(a.quotedSha256()).isEqualTo(AnchorRows.sha256("  long b;"));
        });
        assertThat(merged.flow())
                .singleElement()
                .satisfies(f -> assertThat(f.line()).hasValue(3));
    }

    @Test
    void aDecidedFindingAndAMergedDraftAreNotChangedLiveEither() {
        FindingView promoted = promotedB1();
        // W1 was submitted but left out of the file: a merged draft
        accept(first, submission(W1, "only submitted", Introduced.INTRODUCED, 3, "  long b;"));
        merger.mergeAndPersist(PR, file(B1), first.job());
        // The user decided B1 since, as an export would record it
        History.seed(
                db.dataSource(),
                seeded -> seeded.sql("UPDATE finding SET status = 'FIXED' WHERE key = ?")
                        .param(promoted.key().value())
                        .update());
        FindingView decided = only(B1);
        FindingView mergedDraft = only(W1);
        assertThat(mergedDraft.status()).isEqualTo(FindingStatus.DRAFT);
        assertThat(mergedDraft.origin()).isEqualTo(FindingOrigin.SUBMISSION);

        accept(rereview, submission(B1, "rewritten", Introduced.INTRODUCED, 3, "  long b;"));
        accept(rereview, submission(W1, "rewritten too", Introduced.PRE_EXISTING, 1, "class Svc {"));

        assertThat(only(B1)).isEqualTo(decided);
        assertThat(only(W1)).isEqualTo(mergedDraft);
    }

    @Test
    void aNewIdShowsAtOnceAsADraftAndTheAgentMayReshapeIt() {
        accept(rereview, submission(W1, "first form", Introduced.INTRODUCED, 3, "  long b;"));
        FindingView draft = only(W1);
        assertThat(draft.status()).isEqualTo(FindingStatus.DRAFT);
        assertThat(draft.origin()).isEqualTo(FindingOrigin.SUBMISSION);
        assertThat(draft.title()).isEqualTo("first form");

        accept(rereview, submission(W1, "second form", Introduced.PRE_EXISTING, 1, "class Svc {"));

        FindingView reshaped = only(W1);
        assertThat(reshaped.key()).isEqualTo(draft.key());
        assertThat(reshaped.title()).isEqualTo("second form");
        assertThat(reshaped.introduced()).contains(Introduced.PRE_EXISTING);
        assertThat(reshaped.anchors())
                .singleElement()
                .satisfies(a -> assertThat(a.lines()).isEqualTo(LineRange.line(1)));
    }

    @Test
    void gitIsReadOutsideTheStoresTransactionAndTheDiffOncePerPair() {
        accept(first, submission(W1, "w", Introduced.INTRODUCED, 3, "  long b;"));
        accept(first, submission(B1, "b", Introduced.PRE_EXISTING, 1, "class Svc {"));
        AnchorInput anchor = new AnchorInput(Side.HEAD, SVC, LineRange.line(3), "  long b;", AnchorRole.PRIMARY);
        assertThat(store.submissions()
                        .submitHint(
                                first, new HintSubmission(HintKind.RISK, Optional.of(anchor), Optional.empty(), "h")))
                .isInstanceOf(SubmissionResult.Accepted.class);
        // A rejected submission reads git too, never inside a transaction
        assertThat(store.submissions().submitFinding(first, submission(W1, "w", Introduced.INTRODUCED, 3, "wrong")))
                .isInstanceOf(SubmissionResult.Rejected.class);

        assertThat(gitCalls).isNotEmpty().allSatisfy(call -> assertThat(call).endsWith("outside"));
        assertThat(gitCalls.stream().filter(c -> c.startsWith("diff"))).hasSize(1);
    }

    @Test
    void theFindingCapIsPerJobAndSurvivesARestart() {
        for (int n = 1; n <= SubmissionSink.MAX_FINDINGS_PER_JOB; n++) {
            accept(
                    first,
                    submission(new FindingFileId(PR, Severity.WARNING, n), "w", Introduced.INTRODUCED, 3, "  long b;"));
        }
        // A new store over the same database: the count is in the database, not in memory
        FindingsModule.Store restarted = FindingsModule.store(db.dataSource(), git, git, ids);
        FindingFileId oneMore = new FindingFileId(PR, Severity.WARNING, SubmissionSink.MAX_FINDINGS_PER_JOB + 1);

        SubmissionResult refused = restarted
                .submissions()
                .submitFinding(first, submission(oneMore, "w", Introduced.INTRODUCED, 3, "  long b;"));

        assertThat(refused)
                .isInstanceOfSatisfying(
                        SubmissionResult.Rejected.class,
                        r -> assertThat(r.errors())
                                .singleElement()
                                .asString()
                                .contains("already submitted " + SubmissionSink.MAX_FINDINGS_PER_JOB + " findings"));
        // Resubmitting an id the job already submitted is not a new one, and another job has its own count
        assertThat(restarted
                        .submissions()
                        .submitFinding(first, submission(W1, "again", Introduced.INTRODUCED, 3, "  long b;")))
                .isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(restarted
                        .submissions()
                        .submitFinding(rereview, submission(oneMore, "w", Introduced.INTRODUCED, 3, "  long b;")))
                .isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(restarted.query().submissions(first.job())).hasSize(SubmissionSink.MAX_FINDINGS_PER_JOB);
    }

    @Test
    void theHintCapIsPerJobAndSurvivesARestart() {
        HintSubmission hint = new HintSubmission(HintKind.QUESTION, Optional.empty(), Optional.empty(), "why?");
        for (int i = 0; i < SubmissionSink.MAX_HINTS_PER_JOB; i++) {
            assertThat(store.submissions().submitHint(first, hint)).isInstanceOf(SubmissionResult.Accepted.class);
        }
        FindingsModule.Store restarted = FindingsModule.store(db.dataSource(), git, git, ids);

        assertThat(restarted.submissions().submitHint(first, hint))
                .isInstanceOfSatisfying(
                        SubmissionResult.Rejected.class,
                        r -> assertThat(r.errors())
                                .singleElement()
                                .asString()
                                .contains(SubmissionSink.MAX_HINTS_PER_JOB + " hints"));
        assertThat(restarted.submissions().submitHint(rereview, hint)).isInstanceOf(SubmissionResult.Accepted.class);
    }

    private void accept(ReviewScope scope, FindingSubmission s) {
        assertThat(store.submissions().submitFinding(scope, s)).isInstanceOf(SubmissionResult.Accepted.class);
    }

    private FindingView only(FindingFileId id) {
        return store.query().findings(PR).stream()
                .filter(f -> f.fileId().equals(Optional.of(id)))
                .findFirst()
                .orElseThrow();
    }

    private static FindingSubmission submission(
            FindingFileId id, String title, Introduced introduced, int line, String quoted) {
        return new FindingSubmission(
                id,
                id.letter(),
                title,
                introduced,
                List.of(new AnchorInput(Side.HEAD, SVC, LineRange.line(line), quoted, AnchorRole.PRIMARY)),
                List.of(new FlowStep(Optional.empty(), Optional.of(SVC), OptionalInt.of(line), "here", false)));
    }

    private static ReviewFileView file(FindingFileId... ids) {
        List<Finding> findings = new ArrayList<>();
        for (FindingFileId id : ids) {
            findings.add(new Finding(
                    id,
                    id.letter(),
                    "from the file",
                    Optional.of("Svc.java:1"),
                    Optional.empty(),
                    Optional.of("Open"),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty()));
        }
        return new ReviewFileView(Optional.empty(), findings, List.of(), Optional.empty(), List.of());
    }

    /** Git that records each read and whether a transaction was open on the reading thread. */
    private record Watched(InMemoryGit delegate, List<String> calls) implements GitObjects, DiffSource {
        private void record(String call) {
            calls.add(call + " "
                    + (TransactionSynchronizationManager.isActualTransactionActive() ? "inside" : "outside"));
        }

        @Override
        public PrDiff diff(CommitSha base, CommitSha head) {
            record("diff");
            return delegate.diff(base, head);
        }

        @Override
        public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
            record("blob");
            return delegate.blob(commit, path);
        }

        @Override
        public Optional<CommitSha> resolve(String ref) {
            return delegate.resolve(ref);
        }

        @Override
        public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
            return delegate.mergeBase(a, b);
        }

        @Override
        public List<RepoPath> files(CommitSha commit, String glob) {
            return delegate.files(commit, glob);
        }

        @Override
        public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
            return delegate.isAncestor(ancestor, descendant);
        }

        @Override
        public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
            return delegate.grep(commit, pattern, pathGlob, limit);
        }

        @Override
        public List<LogEntry> log(CommitSha commit, RepoPath path, int limit) {
            return delegate.log(commit, path, limit);
        }

        @Override
        public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
            return delegate.blame(commit, path, lines);
        }
    }
}
