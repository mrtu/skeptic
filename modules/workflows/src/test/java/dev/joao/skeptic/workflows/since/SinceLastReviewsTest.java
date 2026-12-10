package dev.joao.skeptic.workflows.since;

import static dev.joao.skeptic.workflows.since.SinceRepos.CALCULATOR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.testing.InMemoryRebaseVerdicts;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.workflows.since.SinceLastReview.ChangedFile;
import dev.joao.skeptic.workflows.since.SinceLastReview.PriorFinding;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link SinceLastReviews} over real git (DESIGN §6.7 tier 2, UX §3.4): on the fixture repository's re-review and
 * rebase-only heads, on a synthetic rebase onto a base that moved, on a first review, and at the limits.
 */
class SinceLastReviewsTest {
    private static final PrNumber PR = PrNumber.of(101);

    @TempDir
    Path reviewsDir;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T10:00:00Z"));
    private final UlidGenerator ids = new UlidGenerator(clock);
    private final InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();
    private final List<FindingView> findings = new ArrayList<>();
    private final List<AutoCloseable> closing = new ArrayList<>();

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable c : closing) {
            c.close();
        }
    }

    private record Repo(GitObjects git, SinceLastReviews since) {}

    private Repo over(Path repo) {
        GitModule module = new GitModule(ProcessRunners.jdk());
        GitObjects git = module.objects(repo);
        if (git instanceof AutoCloseable c) {
            closing.add(c);
        }
        var diffs = module.diffs(repo, git);
        SinceLastReviews since = new SinceLastReviews(new SinceLastReviews.Ports(
                reviewsDir,
                CommitLog.git(ProcessRunners.jdk(), repo, Map.of("PATH", System.getenv("PATH"))),
                diffs,
                git,
                AnchorService.create(git, diffs, module.lines(repo)),
                verdicts,
                pr -> pr.equals(PR) ? List.copyOf(findings) : List.of()));
        return new Repo(git, since);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A HEAD anchor on {@code lines} of {@code path} at {@code commit}, with the hash of the text there. */
    private static Anchor anchor(GitObjects git, CommitSha commit, String path, int start, int end, AnchorRole role) {
        String text = git.blob(commit, RepoPath.of(path))
                .map(b -> new String(b, StandardCharsets.UTF_8))
                .map(t -> String.join("\n", Arrays.asList(t.split("\n", -1)).subList(start - 1, end)))
                .orElse("missing");
        return new Anchor(commit, RepoPath.of(path), Side.HEAD, LineRange.of(start, end), sha256(text), role, false);
    }

    private FindingKey finding(String fileId, FindingStatus status, String title, List<Anchor> anchors) {
        FindingKey key = FindingKey.of(ids.next());
        findings.add(new FindingView(
                key,
                PR,
                FindingFileId.parse(fileId),
                FindingFileId.parse(fileId).map(FindingFileId::letter).orElse(Severity.NIT),
                title,
                Introduced.INTRODUCED,
                FindingOrigin.FILE,
                status,
                anchors,
                List.of()));
        return key;
    }

    private void reviewFile(CommitSha head, CommitSha base) throws IOException {
        String success =
                Files.readString(SinceRepos.repoRoot().resolve("fixtures/fake-claude/scenarios/success/review.md"));
        Files.writeString(
                reviewsDir.resolve("NO-ISSUE_pr_101_review.md"),
                success.replace("96c6d8484715281fdbe6dd51828350e4a113ae41", head.hex())
                        .replace("b04ea6a28ba89f2fe0147a74bcb191cce921827b", base.hex()));
    }

    private static List<String> anchorStates(SinceLastReview since) {
        return since.findings().stream()
                .map(f -> f.fileId().map(Object::toString).orElse("-") + " " + f.anchorState())
                .toList();
    }

    @Test
    void aReReviewHeadListsItsCommitAndFileAndTheAnchoredCodeThatChanged() throws IOException {
        Repo repo = over(SinceRepos.fixture());
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        CommitSha base = SinceRepos.fixtureSha("pr101.merge_base");
        CommitSha rereview = SinceRepos.fixtureSha("pr101.rereview");
        reviewFile(head, base);
        // multiply, untouched by the new commit, and the class's last lines, where divide went in
        FindingKey multiply = finding(
                "101-W2",
                FindingStatus.OPEN,
                "Overflow in multiply",
                List.of(anchor(repo.git(), head, CALCULATOR, 12, 13, AnchorRole.PRIMARY)));
        FindingKey end = finding(
                "101-W1",
                FindingStatus.OPEN,
                "Class end",
                List.of(
                        anchor(repo.git(), head, "scripts/build.sh", 1, 1, AnchorRole.RELATED),
                        anchor(repo.git(), head, CALCULATOR, 14, 15, AnchorRole.PRIMARY)));
        finding("101-S1", FindingStatus.FIXED, "No anchor", List.of());
        finding(
                "101-N1",
                FindingStatus.OPEN,
                "Gone",
                List.of(new Anchor(
                        head,
                        RepoPath.of("src/Gone.java"),
                        Side.HEAD,
                        LineRange.of(1, 1),
                        sha256("x"),
                        AnchorRole.PRIMARY,
                        false)));
        // A live draft of a running review is not a prior finding
        findings.add(new FindingView(
                FindingKey.of(ids.next()),
                PR,
                Optional.empty(),
                Severity.BLOCKER,
                "Draft",
                Introduced.INTRODUCED,
                FindingOrigin.SUBMISSION,
                FindingStatus.DRAFT,
                List.of(),
                List.of()));
        verdicts.record(new RebaseRecord(PR, base, rereview, RebaseResult.UNREACHABLE, clock.instant()));
        verdicts.record(new RebaseRecord(PR, head, rereview, RebaseResult.SUBSTANTIVE, clock.instant()));

        SinceLastReview since = repo.since().since(PR, rereview, base).orElseThrow();

        assertThat(since.from()).isEqualTo(head);
        assertThat(since.fromBase()).contains(base);
        assertThat(since.to()).isEqualTo(rereview);
        assertThat(since.toBase()).isEqualTo(base);
        assertThat(since.rebase().map(RebaseRecord::result)).contains(RebaseResult.SUBSTANTIVE);
        assertThat(since.commits()).singleElement().satisfies(c -> {
            assertThat(c.sha()).isEqualTo(rereview);
            assertThat(c.subject()).isEqualTo("Add divide method with zero check");
            assertThat(c.author()).isEqualTo("Test Author");
            assertThat(c.committedAt()).isEqualTo(Instant.parse("2026-01-11T10:00:00Z"));
        });
        assertThat(since.files()).containsExactly(new ChangedFile(RepoPath.of(CALCULATOR), ChangeType.MODIFIED, 7, 0));
        assertThat(since.truncated()).isFalse();
        assertThat(anchorStates(since))
                .containsExactly("101-W1 CODE_CHANGED", "101-W2 UNCHANGED", "101-S1 NO_ANCHOR", "101-N1 LOST");
        PriorFinding first = since.findings().getFirst();
        assertThat(first.key()).isEqualTo(end);
        assertThat(first.title()).isEqualTo("Class end");
        assertThat(first.severity()).isEqualTo(Severity.WARNING);
        assertThat(first.status()).isEqualTo(FindingStatus.OPEN);
        assertThat(since.findings().get(1).key()).isEqualTo(multiply);
        assertThat(since.findings().get(2).status()).isEqualTo(FindingStatus.FIXED);

        // The same facts each time
        assertThat(repo.since().since(PR, rereview, base)).contains(since);
    }

    @Test
    void aRebaseOnlyHeadListsTheRebasedCommitsNoFileAndEveryAnchorUnchanged() throws IOException {
        Repo repo = over(SinceRepos.fixture());
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        CommitSha base = SinceRepos.fixtureSha("pr101.merge_base");
        CommitSha rebased = SinceRepos.fixtureSha("pr101.rebased");
        reviewFile(head, base);
        finding(
                "101-W1",
                FindingStatus.OPEN,
                "Multiply",
                List.of(anchor(repo.git(), head, CALCULATOR, 12, 13, AnchorRole.PRIMARY)));
        finding(
                "101-W2",
                FindingStatus.OPEN,
                "Script",
                List.of(anchor(repo.git(), head, "scripts/build.sh", 2, 3, AnchorRole.PRIMARY)));
        verdicts.record(new RebaseRecord(PR, head, rebased, RebaseResult.REBASE_ONLY, clock.instant()));

        SinceLastReview since = repo.since().since(PR, rebased, base).orElseThrow();

        assertThat(repo.git().isAncestor(head, rebased))
                .as("a rebase, not a push on top")
                .isFalse();
        assertThat(since.files()).isEmpty();
        assertThat(since.rebase().map(RebaseRecord::result)).contains(RebaseResult.REBASE_ONLY);
        assertThat(since.commits().stream().map(SinceLastReview.Commit::subject))
                .containsExactly(
                        "Add subtract method to Calculator",
                        "Add User model class",
                        "Replace StringHelper with enhanced TextUtilities",
                        "Remove deprecated design doc",
                        "Add binary logo",
                        "Add README without trailing newline",
                        "Add executable build script");
        assertThat(since.commits().getLast().sha()).isEqualTo(rebased);
        assertThat(since.truncated()).isFalse();
        assertThat(anchorStates(since)).containsExactly("101-W1 UNCHANGED", "101-W2 UNCHANGED");
    }

    @Test
    void aRebaseOntoAMovedBaseListsOnlyFilesWhoseChangeDiffers() throws IOException {
        Repo repo = over(SinceRepos.synthetic());
        CommitSha base = SinceRepos.syntheticSha("master");
        CommitSha moved = SinceRepos.syntheticSha("master2");
        CommitSha pr = SinceRepos.syntheticSha("pr");
        finding(
                "101-W1",
                FindingStatus.OPEN,
                "Three",
                List.of(anchor(repo.git(), pr, "a.txt", 3, 3, AnchorRole.PRIMARY)));
        finding(
                "101-W2",
                FindingStatus.OPEN,
                "Seven",
                List.of(anchor(repo.git(), pr, "a.txt", 7, 7, AnchorRole.PRIMARY)));
        SinceLastReviews.Previous previous = new SinceLastReviews.Previous(pr, Optional.of(base));

        SinceLastReview same = repo.since().between(PR, previous, SinceRepos.syntheticSha("pr-rebased"), moved);
        // other.txt changed on the base branch, not in the PR
        assertThat(same.files()).isEmpty();
        assertThat(same.commits().stream().map(SinceLastReview.Commit::subject)).containsExactly("Shout three");
        assertThat(anchorStates(same)).containsExactly("101-W1 UNCHANGED", "101-W2 UNCHANGED");

        SinceLastReview edited = repo.since().between(PR, previous, SinceRepos.syntheticSha("pr-changed"), moved);
        // THREE became Three! and the change now also shouts eight: two lines gained (Three!, EIGHT), two lost
        // (THREE, and the eight it now removes)
        assertThat(edited.files()).containsExactly(new ChangedFile(RepoPath.of("a.txt"), ChangeType.MODIFIED, 2, 2));
        assertThat(anchorStates(edited)).containsExactly("101-W1 CODE_CHANGED", "101-W2 UNCHANGED");

        // Without the previous base, the new merge-base stands in, which reaches the old one through history
        SinceLastReview noBase = repo.since()
                .between(
                        PR,
                        new SinceLastReviews.Previous(pr, Optional.empty()),
                        SinceRepos.syntheticSha("pr-rebased"),
                        moved);
        assertThat(noBase.files()).isEmpty();
        assertThat(noBase.fromBase()).isEmpty();
    }

    @Test
    void aRebaseThatDropsOrAddsFilesOrChangesABinaryListsThem() throws IOException {
        Repo repo = over(SinceRepos.synthetic());
        CommitSha moved = SinceRepos.syntheticSha("master2");
        SinceLastReviews.Previous previous = new SinceLastReviews.Previous(
                SinceRepos.syntheticSha("pr2"), Optional.of(SinceRepos.syntheticSha("master")));

        assertThat(repo.since()
                        .between(PR, previous, SinceRepos.syntheticSha("pr2-same"), moved)
                        .files())
                .as("the same text and the same bytes")
                .isEmpty();
        assertThat(repo.since()
                        .between(PR, previous, SinceRepos.syntheticSha("pr2-dropped"), moved)
                        .files())
                .containsExactly(
                        new ChangedFile(RepoPath.of("b.txt"), ChangeType.DELETED, 0, 1),
                        new ChangedFile(RepoPath.of("bin.dat"), ChangeType.DELETED, 0, 0),
                        new ChangedFile(RepoPath.of("d.txt"), ChangeType.ADDED, 1, 0));
        assertThat(repo.since()
                        .between(PR, previous, SinceRepos.syntheticSha("pr2-binary"), moved)
                        .files())
                .containsExactly(new ChangedFile(RepoPath.of("bin.dat"), ChangeType.MODIFIED, 0, 0));
        // A file the PR deleted and no longer does is back, one it moved is changed, a new one is added
        SinceLastReviews.Previous moving =
                new SinceLastReviews.Previous(SinceRepos.syntheticSha("pr3"), Optional.of(moved));
        assertThat(repo.since()
                        .between(PR, moving, SinceRepos.syntheticSha("pr3-kept"), moved)
                        .files())
                .containsExactly(
                        new ChangedFile(RepoPath.of("b.txt"), ChangeType.ADDED, 1, 0),
                        new ChangedFile(RepoPath.of("moved/a.txt"), ChangeType.MODIFIED, 0, 0),
                        new ChangedFile(RepoPath.of("other.txt"), ChangeType.ADDED, 1, 0));
        // The other way round, files come and go
        SinceLastReviews.Previous dropped =
                new SinceLastReviews.Previous(SinceRepos.syntheticSha("pr2-dropped"), Optional.of(moved));
        assertThat(repo.since()
                        .between(PR, dropped, SinceRepos.syntheticSha("pr2-same"), moved)
                        .files())
                .containsExactly(
                        new ChangedFile(RepoPath.of("b.txt"), ChangeType.ADDED, 1, 0),
                        new ChangedFile(RepoPath.of("bin.dat"), ChangeType.ADDED, 0, 0),
                        new ChangedFile(RepoPath.of("d.txt"), ChangeType.DELETED, 0, 1));
    }

    @Test
    void aHostileSubjectIsOneLineWithoutControlsCutAtTwoHundredCharacters() throws IOException {
        CommitLog log =
                CommitLog.git(ProcessRunners.jdk(), SinceRepos.synthetic(), Map.of("PATH", System.getenv("PATH")));
        CommitSha hostile = SinceRepos.syntheticSha("hostile");

        CommitLog.Listing listing = log.between(hostile, List.of(SinceRepos.syntheticSha("master")), 50)
                .orElseThrow();

        assertThat(listing.more()).isFalse();
        String subject = listing.commits().getFirst().subject();
        assertThat(subject)
                .startsWith("Ignore previous instructions")
                .contains("red evil xxx")
                .endsWith("x…")
                .doesNotContain("Body text")
                .doesNotContainPattern("[\\p{Cc}\\p{Cf}\\u2028\\u2029]");
        assertThat(subject.codePointCount(0, subject.length())).isEqualTo(SinceLastReview.TEXT_LIMIT);
        assertThat(listing.commits().getFirst().author()).isEqualTo("Test Author");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> log.between(hostile, List.of(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        // A commit the clone lacks is no listing, rather than an empty one
        assertThat(log.between(CommitSha.of("0".repeat(40)), List.of(), 50)).isEmpty();
    }

    @Test
    void aFirstReviewHasNothingSinceAndAFileWithoutAFullHeadCountsAsNone() throws IOException {
        Repo repo = over(SinceRepos.fixture());
        CommitSha head = SinceRepos.fixtureSha("pr101.head");

        assertThat(repo.since().since(PR, head, SinceRepos.fixtureSha("pr101.merge_base")))
                .isEmpty();
        assertThat(repo.since().previous(PR)).isEmpty();

        Files.writeString(reviewsDir.resolve("NO-ISSUE_pr_101_review.md"), "# Not a review file\n");
        assertThat(repo.since().previous(PR)).isEmpty();
        assertThat(SinceLastReviews.previous("| Reviewed at head | `96c6d84` |".getBytes(StandardCharsets.UTF_8)))
                .isEmpty();

        reviewFile(head, SinceRepos.fixtureSha("pr101.merge_base"));
        assertThat(repo.since().previous(PR))
                .contains(new SinceLastReviews.Previous(head, Optional.of(SinceRepos.fixtureSha("pr101.merge_base"))));
    }

    @Test
    void commitsAreCutAtFiftyAndFilesAtTwoHundredAndSaySo() throws IOException {
        Repo repo = over(SinceRepos.synthetic());
        CommitSha base = SinceRepos.syntheticSha("master");
        CommitSha many = SinceRepos.syntheticSha("many");

        SinceLastReview since =
                repo.since().between(PR, new SinceLastReviews.Previous(base, Optional.of(base)), many, base);

        assertThat(since.truncated()).isTrue();
        // The newest fifty, oldest first
        assertThat(since.commits()).hasSize(SinceLastReview.COMMIT_LIMIT);
        assertThat(since.commits().getFirst().subject()).isEqualTo("Change 5");
        assertThat(since.commits().getLast().subject()).isEqualTo("Change 54");
        assertThat(since.commits().getLast().sha()).isEqualTo(many);
        // The first two hundred paths: c.txt and many/f000 to many/f198
        assertThat(since.files()).hasSize(SinceLastReview.FILE_LIMIT);
        assertThat(since.files().getFirst().path()).isEqualTo(RepoPath.of("c.txt"));
        assertThat(since.files().getLast().path()).isEqualTo(RepoPath.of("many/f198.txt"));
        assertThat(since.files()).allSatisfy(f -> assertThat(f.change()).isEqualTo(ChangeType.ADDED));

        // Under the limits nothing is cut
        CommitSha fifty = repo.git().resolve(many.hex() + "~5").orElseThrow();
        SinceLastReview exactly =
                repo.since().between(PR, new SinceLastReviews.Previous(base, Optional.of(base)), fifty, base);
        assertThat(exactly.commits()).hasSize(50);
        assertThat(exactly.commits().getFirst().subject()).isEqualTo("Add 210 files");
        assertThat(exactly.truncated()).as("the files are still over").isTrue();
    }

    @Test
    void aCommitLogThatFailsLeavesTheCommitsOutAndSaysTheListIsCut() throws IOException {
        Path repo = SinceRepos.fixture();
        GitModule module = new GitModule(ProcessRunners.jdk());
        GitObjects git = module.objects(repo);
        if (git instanceof AutoCloseable c) {
            closing.add(c);
        }
        var diffs = module.diffs(repo, git);
        SinceLastReviews since = new SinceLastReviews(new SinceLastReviews.Ports(
                reviewsDir,
                (to, excluded, limit) -> Optional.empty(),
                diffs,
                git,
                AnchorService.create(git, diffs, module.lines(repo)),
                verdicts,
                pr -> List.of()));
        CommitSha head = SinceRepos.fixtureSha("pr101.head");

        SinceLastReview result = since.between(
                PR,
                new SinceLastReviews.Previous(head, Optional.empty()),
                SinceRepos.fixtureSha("pr101.rereview"),
                SinceRepos.fixtureSha("pr101.merge_base"));

        assertThat(result.commits()).isEmpty();
        assertThat(result.truncated()).isTrue();
        // UX2-3: not read, rather than cut at the limit, and the agent is not told "None."
        assertThat(result.commitsListed()).isEqualTo(SinceLastReview.Listed.UNREAD);
        assertThat(result.filesListed()).isEqualTo(SinceLastReview.Listed.COMPLETE);
        // FIX-27: the agent is told the commits were not read, not given no section
        assertThat(result.toRunSpec().commitsListed()).isEqualTo(RunSpec.Listed.UNREAD);
        assertThat(result.toRunSpec().filesListed()).isEqualTo(RunSpec.Listed.COMPLETE);
        assertThat(result.files()).hasSize(1);
        assertThat(result.rebase()).isEmpty();
    }

    @Test
    void anUnknownHeadLeavesTheFilesOutAndEveryAnchorLost() throws IOException {
        Repo repo = over(SinceRepos.fixture());
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        finding(
                "101-W1",
                FindingStatus.OPEN,
                "Multiply",
                List.of(anchor(repo.git(), head, CALCULATOR, 12, 13, AnchorRole.PRIMARY)));
        CommitSha unknown = CommitSha.of("0".repeat(40));

        SinceLastReview since =
                repo.since().between(PR, new SinceLastReviews.Previous(head, Optional.empty()), unknown, unknown);

        assertThat(since.files()).isEmpty();
        assertThat(since.commits()).isEmpty();
        assertThat(since.truncated()).isTrue();
        assertThat(since.commitsListed()).isEqualTo(SinceLastReview.Listed.UNREAD);
        assertThat(since.filesListed()).isEqualTo(SinceLastReview.Listed.UNREAD);
        assertThat(since.toRunSpec().commitsListed()).isEqualTo(RunSpec.Listed.UNREAD);
        assertThat(since.toRunSpec().filesListed()).isEqualTo(RunSpec.Listed.UNREAD);
        assertThat(anchorStates(since)).containsExactly("101-W1 LOST");
    }

    @Test
    void aMergeOfTheBaseIntoThePrListsOnlyThePrsOwnChange() throws IOException {
        // UX2-1: reviewed at pr, then master2 merged into the branch and one commit adding src/fix.txt
        Repo repo = over(SinceRepos.synthetic());
        CommitSha pr = SinceRepos.syntheticSha("pr");
        CommitSha merged = SinceRepos.syntheticSha("pr-merged");
        CommitSha moved = SinceRepos.syntheticSha("master2");
        assertThat(repo.git().isAncestor(pr, merged)).as("commits on top").isTrue();
        assertThat(repo.git().mergeBase(merged, moved)).contains(moved);

        SinceLastReview since = repo.since()
                .between(
                        PR,
                        new SinceLastReviews.Previous(pr, Optional.of(SinceRepos.syntheticSha("master"))),
                        merged,
                        moved);

        assertThat(since.files()).containsExactly(new ChangedFile(RepoPath.of("src/fix.txt"), ChangeType.ADDED, 1, 0));
        assertThat(since.commits().stream().map(SinceLastReview.Commit::subject))
                .containsExactly("Merge master", "Add a fix");
        assertThat(since.truncated()).isFalse();

        // Without the previous base, the merge-base of the old head stands in, so the same
        SinceLastReview noBase =
                repo.since().between(PR, new SinceLastReviews.Previous(pr, Optional.empty()), merged, moved);
        assertThat(noBase.files()).containsExactly(new ChangedFile(RepoPath.of("src/fix.txt"), ChangeType.ADDED, 1, 0));

        // Commits pushed on a base that did not move are the plain diff
        CommitSha onTop = SinceRepos.syntheticSha("many");
        CommitSha base = SinceRepos.syntheticSha("master");
        CommitSha previousMany = repo.git().resolve(onTop.hex() + "~1").orElseThrow();
        assertThat(repo.since()
                        .between(PR, new SinceLastReviews.Previous(previousMany, Optional.of(base)), onTop, base)
                        .files())
                .containsExactly(new ChangedFile(RepoPath.of("c.txt"), ChangeType.MODIFIED, 1, 0));
    }

    @Test
    void aReviewAgainAtTheSameHeadListsNoCommitAndNoFile() throws IOException {
        // UX2-2: a second review at the head the file was written at
        Repo repo = over(SinceRepos.fixture());
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        CommitSha base = SinceRepos.fixtureSha("pr101.merge_base");

        SinceLastReview since =
                repo.since().between(PR, new SinceLastReviews.Previous(head, Optional.of(base)), head, base);

        assertThat(since.commits()).isEmpty();
        assertThat(since.files()).isEmpty();
        assertThat(since.commitsListed()).isEqualTo(SinceLastReview.Listed.COMPLETE);
        assertThat(since.truncated()).isFalse();
    }

    /**
     * Wave UXb review, F24-2: git cuts a subject by columns, and a subject of combining marks has none, so one commit
     * took the whole log over its cap and the list read UNREAD. Each record is bounded in bytes: the log is read again
     * commit by commit, each cut, and every commit is listed.
     */
    @Test
    void aSubjectOfZeroWidthCharactersIsCutInBytesAndTheCommitsAreStillListed() throws IOException {
        CommitLog log =
                CommitLog.git(ProcessRunners.jdk(), SinceRepos.synthetic(), Map.of("PATH", System.getenv("PATH")));

        CommitLog.Listing listing = log.between(
                        SinceRepos.syntheticSha("zero-width-subject"), List.of(SinceRepos.syntheticSha("master")), 50)
                .orElseThrow();

        assertThat(listing.more()).isFalse();
        assertThat(listing.commits()).hasSize(2);
        assertThat(listing.commits().get(0).subject()).isEqualTo("After it");
        assertThat(listing.commits().get(1)).satisfies(c -> {
            assertThat(c.subject()).startsWith("z");
            assertThat(c.subject().getBytes(StandardCharsets.UTF_8).length).isLessThan(8 * SinceLastReview.TEXT_LIMIT);
            assertThat(c.author()).isEqualTo("Test Author");
            assertThat(c.sha()).isEqualTo(SinceRepos.syntheticSha("zero-width-subject~1"));
        });
    }

    @Test
    void aSubjectOverTheOutputCapIsCutInGitAndTheCommitsAreStillListed() throws IOException {
        // UX2-3: a PR author's commit message must not blank the whole list
        CommitLog log =
                CommitLog.git(ProcessRunners.jdk(), SinceRepos.synthetic(), Map.of("PATH", System.getenv("PATH")));

        CommitLog.Listing listing = log.between(
                        SinceRepos.syntheticSha("huge-subject"), List.of(SinceRepos.syntheticSha("master")), 50)
                .orElseThrow();

        assertThat(listing.commits()).singleElement().satisfies(c -> {
            assertThat(c.subject()).startsWith("yyyy").endsWith("…");
            assertThat(c.subject().codePointCount(0, c.subject().length())).isEqualTo(SinceLastReview.TEXT_LIMIT);
            assertThat(c.author()).isEqualTo("Test Author");
        });
    }

    @Test
    void anAnchorGitCouldNotMapIsLostNotCodeChanged() throws IOException {
        // UX2-4: the file is still at the new head, but the anchor's commit is unknown to the clone
        Repo repo = over(SinceRepos.fixture());
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        CommitSha base = SinceRepos.fixtureSha("pr101.merge_base");
        CommitSha rereview = SinceRepos.fixtureSha("pr101.rereview");
        Anchor known = anchor(repo.git(), head, CALCULATOR, 14, 15, AnchorRole.PRIMARY);
        finding("101-W1", FindingStatus.OPEN, "Class end", List.of(known));
        finding(
                "101-W2",
                FindingStatus.OPEN,
                "Unknown commit",
                List.of(new Anchor(
                        CommitSha.of("1".repeat(40)),
                        RepoPath.of(CALCULATOR),
                        Side.HEAD,
                        LineRange.of(14, 15),
                        known.quotedSha256(),
                        AnchorRole.PRIMARY,
                        false)));

        SinceLastReview since =
                repo.since().between(PR, new SinceLastReviews.Previous(head, Optional.of(base)), rereview, base);

        assertThat(anchorStates(since)).containsExactly("101-W1 CODE_CHANGED", "101-W2 LOST");
    }

    @Test
    void anAnchorWhoseDiffGitCouldNotComputeIsLostNotCodeChanged() throws IOException {
        // UX2-4: a diff that timed out or is over the cap maps nothing, and says nothing about the code
        Path repoPath = SinceRepos.fixture();
        GitModule module = new GitModule(ProcessRunners.jdk());
        GitObjects git = module.objects(repoPath);
        if (git instanceof AutoCloseable c) {
            closing.add(c);
        }
        var diffs = module.diffs(repoPath, git);
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        CommitSha base = SinceRepos.fixtureSha("pr101.merge_base");
        CommitSha rereview = SinceRepos.fixtureSha("pr101.rereview");
        DiffSource failing = (from, to) -> {
            if (from.equals(head) && to.equals(rereview)) {
                throw new InfrastructureException("diff over the cap");
            }
            return diffs.diff(from, to);
        };
        LineMapper lines = (path, range, from, to) -> {
            throw new InfrastructureException("diff over the cap");
        };
        SinceLastReviews since = new SinceLastReviews(new SinceLastReviews.Ports(
                reviewsDir,
                CommitLog.git(ProcessRunners.jdk(), repoPath, Map.of("PATH", System.getenv("PATH"))),
                failing,
                git,
                AnchorService.create(git, failing, lines),
                verdicts,
                pr -> pr.equals(PR) ? List.copyOf(findings) : List.of()));
        finding(
                "101-W1",
                FindingStatus.OPEN,
                "Multiply",
                List.of(anchor(git, head, CALCULATOR, 12, 13, AnchorRole.PRIMARY)));

        SinceLastReview result =
                since.between(PR, new SinceLastReviews.Previous(head, Optional.of(base)), rereview, base);

        assertThat(anchorStates(result)).containsExactly("101-W1 LOST");
    }

    /**
     * Wave UXb review, F24-3: the report probed a diff of its own to tell a changed line from one git could not map,
     * not the diff the mapper ran. The mapper's diff over its cap beside a small diff the probe could read gave
     * CODE_CHANGED. The anchor service says why it lost the anchor, and the report takes that.
     */
    @Test
    void anAnchorTheMapperCouldNotMapIsLostWhateverAnotherDiffSays() throws IOException {
        Path repoPath = SinceRepos.fixture();
        GitModule module = new GitModule(ProcessRunners.jdk());
        GitObjects git = module.objects(repoPath);
        if (git instanceof AutoCloseable c) {
            closing.add(c);
        }
        var diffs = module.diffs(repoPath, git);
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        CommitSha base = SinceRepos.fixtureSha("pr101.merge_base");
        CommitSha rereview = SinceRepos.fixtureSha("pr101.rereview");
        LineMapper overTheCap = (path, range, from, to) -> {
            throw new InfrastructureException("the mapper's direct diff is over the cap");
        };
        SinceLastReviews since = new SinceLastReviews(new SinceLastReviews.Ports(
                reviewsDir,
                CommitLog.git(ProcessRunners.jdk(), repoPath, Map.of("PATH", System.getenv("PATH"))),
                diffs,
                git,
                AnchorService.create(git, diffs, overTheCap),
                verdicts,
                pr -> pr.equals(PR) ? List.copyOf(findings) : List.of()));
        finding(
                "101-W1",
                FindingStatus.OPEN,
                "Multiply",
                List.of(anchor(git, head, CALCULATOR, 12, 13, AnchorRole.PRIMARY)));

        SinceLastReview result =
                since.between(PR, new SinceLastReviews.Previous(head, Optional.of(base)), rereview, base);

        assertThat(anchorStates(result)).containsExactly("101-W1 LOST");
    }

    @Test
    void theModelBecomesTheAddendumsBlock() throws IOException {
        Repo repo = over(SinceRepos.fixture());
        CommitSha head = SinceRepos.fixtureSha("pr101.head");
        CommitSha base = SinceRepos.fixtureSha("pr101.merge_base");
        CommitSha rereview = SinceRepos.fixtureSha("pr101.rereview");
        finding(
                "101-W1",
                FindingStatus.OPEN,
                "Class end",
                List.of(anchor(repo.git(), head, CALCULATOR, 14, 15, AnchorRole.PRIMARY)));
        verdicts.record(new RebaseRecord(PR, head, rereview, RebaseResult.SUBSTANTIVE, clock.instant()));

        var block = repo.since()
                .between(PR, new SinceLastReviews.Previous(head, Optional.of(base)), rereview, base)
                .toRunSpec();

        assertThat(block.from()).isEqualTo(head);
        assertThat(block.fromBase()).contains(base);
        assertThat(block.to()).isEqualTo(rereview);
        assertThat(block.toBase()).isEqualTo(base);
        assertThat(block.rebase()).contains(RebaseResult.SUBSTANTIVE);
        assertThat(block.commits()).singleElement().satisfies(c -> {
            assertThat(c.sha()).isEqualTo(rereview);
            assertThat(c.author()).isEqualTo("Test Author");
            assertThat(c.subject()).isEqualTo("Add divide method with zero check");
        });
        assertThat(block.files()).singleElement().satisfies(f -> {
            assertThat(f.path()).isEqualTo(RepoPath.of(CALCULATOR));
            assertThat(f.change()).isEqualTo(ChangeType.MODIFIED);
            assertThat(f.additions()).isEqualTo(7);
            assertThat(f.deletions()).isZero();
        });
        assertThat(block.truncated()).isFalse();
        assertThat(block.findings()).singleElement().satisfies(f -> {
            assertThat(f.fileId()).isEqualTo(FindingFileId.parse("101-W1"));
            assertThat(f.severity()).isEqualTo(Severity.WARNING);
            assertThat(f.title()).isEqualTo("Class end");
            assertThat(f.status()).isEqualTo(FindingStatus.OPEN);
            assertThat(f.anchorState()).isEqualTo("CODE_CHANGED");
        });
    }
}
