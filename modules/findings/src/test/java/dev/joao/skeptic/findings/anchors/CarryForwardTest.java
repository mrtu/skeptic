package dev.joao.skeptic.findings.anchors;

import static dev.joao.skeptic.findings.anchors.AnchorRepo.CORE;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.OLD;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.RENAMED;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.USER;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.UTIL;
import static dev.joao.skeptic.findings.anchors.FileOnlyAnchorTest.W1;
import static dev.joao.skeptic.findings.anchors.FileOnlyAnchorTest.finding;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.findings.anchors.LocationResult.Placed;
import dev.joao.skeptic.findings.anchors.LocationResult.Placement;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Carried-forward findings: anchored at the head of the log entry where their block last changed, then remapped. */
class CarryForwardTest {
    private static final FindingFileId W2 = new FindingFileId(PrNumber.of(101), Severity.WARNING, 2);
    private static final LocalDate SKILL = LocalDate.of(2026, 9, 9);

    private final InMemoryGit git = AnchorRepo.git();
    private final AnchorService service = AnchorService.create(git, git, git);
    private final Heads h2 = new Heads(git.sha("h2"), git.sha("m0"));

    private static LogEntry entry(int day, String sha, DispositionRow... rows) {
        return new LogEntry(LocalDate.of(2026, 1, day), "re-review", sha, SKILL, "Approve", List.of(rows));
    }

    private static DispositionRow row(FindingFileId id, Disposition d) {
        return new DispositionRow(id, d, "because");
    }

    private static Finding where(String where) {
        return finding(W1, Optional.of(where));
    }

    // lastChange: which log entry's head the Where refers to

    @Test
    void raisedOnlyOnce() {
        LogEntry initial = entry(10, "aaaaaaa", row(W1, Disposition.OPEN));

        assertThat(service.lastChange(where("a/X.java:1"), List.of(initial), Optional.empty()))
                .contains(initial);
    }

    @Test
    void keptOpenIsNotAChange() {
        LogEntry initial = entry(10, "aaaaaaa", row(W1, Disposition.OPEN));
        LogEntry second = entry(12, "bbbbbbb", row(W1, Disposition.OPEN));
        LogEntry third = entry(13, "ccccccc", row(W1, Disposition.OPEN));

        assertThat(service.lastChange(where("a/X.java:1"), List.of(third, second, initial), Optional.empty()))
                .contains(initial);
    }

    @Test
    void regressedIsAChange() {
        LogEntry initial = entry(10, "aaaaaaa", row(W1, Disposition.OPEN));
        LogEntry regressed = entry(12, "bbbbbbb", row(W1, Disposition.REGRESSED));
        LogEntry after = entry(13, "ccccccc", row(W1, Disposition.OPEN));

        assertThat(service.lastChange(where("a/X.java:1"), List.of(after, regressed, initial), Optional.empty()))
                .contains(regressed);
    }

    @Test
    void reopenedAfterAClosingDispositionIsAChange() {
        for (Disposition closing : List.of(Disposition.FIXED, Disposition.NOT_RELEVANT, Disposition.VOIDED)) {
            LogEntry initial = entry(10, "aaaaaaa", row(W1, Disposition.OPEN));
            LogEntry closed = entry(12, "bbbbbbb", row(W1, closing));
            LogEntry reopened = entry(13, "ccccccc", row(W1, Disposition.OPEN));
            LogEntry kept = entry(14, "ddddddd", row(W1, Disposition.OPEN));

            assertThat(service.lastChange(
                            where("a/X.java:1"), List.of(kept, reopened, closed, initial), Optional.empty()))
                    .as(closing.label())
                    .contains(reopened);
        }
    }

    @Test
    void closingIsNotAChange() {
        LogEntry initial = entry(10, "aaaaaaa", row(W1, Disposition.OPEN));
        LogEntry fixed = entry(12, "bbbbbbb", row(W1, Disposition.FIXED));

        assertThat(service.lastChange(where("a/X.java:1"), List.of(fixed, initial), Optional.empty()))
                .contains(initial);
    }

    @Test
    void rowsForOtherFindingsAreIgnored() {
        LogEntry initial = entry(10, "aaaaaaa", row(W2, Disposition.OPEN));
        LogEntry raised = entry(12, "bbbbbbb", row(W2, Disposition.REGRESSED), row(W1, Disposition.OPEN));
        LogEntry other = entry(13, "ccccccc", row(W2, Disposition.REGRESSED));

        assertThat(service.lastChange(where("a/X.java:1"), List.of(other, raised, initial), Optional.empty()))
                .contains(raised);
    }

    @Test
    void noRowMeansTheCurrentHead() {
        LogEntry initial = entry(10, "aaaaaaa", row(W2, Disposition.OPEN));

        assertThat(service.lastChange(where("a/X.java:1"), List.of(initial), Optional.empty()))
                .isEmpty();
        assertThat(service.lastChange(where("a/X.java:1"), List.of(), Optional.empty()))
                .isEmpty();
    }

    @Test
    void aWhereThatDiffersFromThePreviousFileChangedInTheNewestEntry() {
        LogEntry initial = entry(10, "aaaaaaa", row(W1, Disposition.OPEN));
        LogEntry newest = entry(12, "bbbbbbb", row(W1, Disposition.OPEN));

        assertThat(service.lastChange(where("a/X.java:5"), List.of(newest, initial), Optional.of(where("a/X.java:1"))))
                .contains(newest);
        assertThat(service.lastChange(
                        where("a/X.java:5"), List.of(newest, initial), Optional.of(finding(W1, Optional.empty()))))
                .contains(newest);
    }

    @Test
    void aWhereEqualToThePreviousFileFollowsTheLog() {
        LogEntry initial = entry(10, "aaaaaaa", row(W1, Disposition.OPEN));
        LogEntry newest = entry(12, "bbbbbbb", row(W1, Disposition.OPEN));

        assertThat(service.lastChange(where("a/X.java:1"), List.of(newest, initial), Optional.of(where("a/X.java:1"))))
                .contains(initial);
    }

    // anchorFromFile with a carried-forward finding

    private List<LogEntry> raisedAtH1() {
        return List.of(
                entry(12, git.sha("h2").hex(), row(W1, Disposition.OPEN)),
                entry(10, git.sha("h1").hex(), row(W1, Disposition.OPEN)));
    }

    private WhereAnchors carried(String where) {
        return service.anchorFromFile(where(where), raisedAtH1(), Optional.empty(), h2);
    }

    private static List<Placement> placements(WhereAnchors result) {
        return result.locations().stream()
                .flatMap(l -> l.lines().stream())
                .map(Placed::placement)
                .toList();
    }

    @Test
    void shiftedLinesAreMovedToTheCurrentHead() {
        WhereAnchors result = carried("User.java:5-6");

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.LOG_ENTRY);
        assertThat(result.writtenAt()).isEqualTo(git.sha("h1"));
        assertThat(placements(result)).containsExactly(Placement.MOVED);
        DerivedAnchor d = result.anchors().getFirst();
        assertThat(d.anchor().commit()).isEqualTo(git.sha("h2"));
        assertThat(d.anchor().lines()).isEqualTo(LineRange.of(8, 9));
        assertThat(d.anchor().role()).isEqualTo(AnchorRole.PRIMARY);
        assertThat(d.anchor().derived()).isTrue();
        assertThat(d.quotedText()).isEqualTo("user5\nuser6");
    }

    @Test
    void unchangedLinesAreMapped() {
        WhereAnchors result = carried("src/core/Calculator.java:1-2");

        assertThat(placements(result)).containsExactly(Placement.MAPPED);
        assertThat(result.anchors().getFirst().anchor().commit()).isEqualTo(git.sha("h2"));
    }

    @Test
    void editedLinesAreLostAndTheNextAnchorBecomesPrimary() {
        WhereAnchors result = carried("src/core/Calculator.java:6-8, User.java:1");

        assertThat(placements(result)).containsExactly(Placement.LOST, Placement.MOVED);
        assertThat(result.anchors()).singleElement().satisfies(d -> {
            assertThat(d.anchor().path()).isEqualTo(RepoPath.of(USER));
            assertThat(d.anchor().lines()).isEqualTo(LineRange.line(4));
            assertThat(d.anchor().role()).isEqualTo(AnchorRole.PRIMARY);
        });
    }

    @Test
    void aRenamedFileIsFollowed() {
        WhereAnchors result = carried("Thing.java:2-3");

        assertThat(placements(result)).containsExactly(Placement.MOVED);
        assertThat(result.anchors().getFirst().anchor().path()).isEqualTo(RepoPath.of(RENAMED));
    }

    @Test
    void basenamesResolveAmongTheFilesChangedAtTheOldHead() {
        // Thing.java is no longer a changed path at h2 (it was renamed), but it was at h1
        assertThat(carried("Thing.java:1").locations().getFirst().resolution())
                .isInstanceOf(PathResolution.Resolved.class);
        assertThat(carried("Calculator.java:1").locations().getFirst().resolution())
                .isEqualTo(new PathResolution.Ambiguous(List.of(RepoPath.of(CORE), RepoPath.of(UTIL))));
    }

    @Test
    void linesPastTheEndAtTheOldHeadAreReported() {
        // User.java has 21 lines at h1 and 24 at h2
        assertThat(placements(carried("User.java:23"))).containsExactly(Placement.PAST_END);
    }

    @Test
    void aDeletedFileFollowsTheMergeBaseAfterARebase() {
        Heads rebased = new Heads(git.sha("r1"), git.sha("m1"));

        WhereAnchors result = service.anchorFromFile(
                where("Old.java:2"),
                List.of(entry(10, git.sha("h1").hex(), row(W1, Disposition.OPEN))),
                Optional.empty(),
                rebased);

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.LOG_ENTRY);
        DerivedAnchor d = result.anchors().getFirst();
        assertThat(d.anchor().side()).isEqualTo(Side.BASE);
        assertThat(d.anchor().commit()).isEqualTo(git.sha("m1"));
        assertThat(d.anchor().path()).isEqualTo(RepoPath.of(OLD));
        assertThat(d.anchor().lines()).isEqualTo(LineRange.line(3));
    }

    @Test
    void aBlockChangedAtTheCurrentHeadIsNotRemapped() {
        List<LogEntry> log = List.of(
                entry(12, git.sha("h2").hex(), row(W1, Disposition.REGRESSED)),
                entry(10, git.sha("h1").hex(), row(W1, Disposition.OPEN)));

        WhereAnchors result = service.anchorFromFile(where("User.java:5"), log, Optional.empty(), h2);

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.CURRENT_HEAD);
        assertThat(result.writtenAt()).isEqualTo(git.sha("h2"));
        assertThat(placements(result)).containsExactly(Placement.AT_HEAD);
        assertThat(result.anchors().getFirst().quotedText()).isEqualTo("user2");
    }

    @Test
    void aShortShaPrefixOfTheCurrentHeadNeedsNoLookup() {
        // The plain repository has no refs, so resolving the short sha would fail
        List<LogEntry> log = List.of(entry(12, git.sha("h2").hex().substring(0, 7), row(W1, Disposition.OPEN)));

        WhereAnchors result = service.anchorFromFile(where("User.java:5"), log, Optional.empty(), h2);

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.CURRENT_HEAD);
        assertThat(placements(result)).containsExactly(Placement.AT_HEAD);
    }

    @Test
    void aShortShaIsResolvedThroughGit() {
        InMemoryGit shortShas = AnchorRepo.gitWithShortShas(7);
        AnchorService withRefs = AnchorService.create(shortShas, shortShas, shortShas);
        List<LogEntry> log = List.of(
                entry(12, shortShas.sha("h2").hex().substring(0, 7), row(W1, Disposition.OPEN)),
                entry(10, shortShas.sha("h1").hex().substring(0, 7), row(W1, Disposition.OPEN)));

        WhereAnchors result = withRefs.anchorFromFile(
                where("User.java:5"), log, Optional.empty(), new Heads(shortShas.sha("h2"), shortShas.sha("m0")));

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.LOG_ENTRY);
        assertThat(result.writtenAt()).isEqualTo(shortShas.sha("h1"));
        assertThat(result.anchors().getFirst().anchor().lines()).isEqualTo(LineRange.line(8));
    }

    @Test
    void anUnknownEntryHeadGivesNoAnchor() {
        // The lines were written for a head the clone no longer has (a force-push): line 5 at h2 is not what was
        // cited, so no anchor is guessed (N2-3)
        List<LogEntry> log = List.of(entry(10, "abcdef1", row(W1, Disposition.OPEN)));

        WhereAnchors result = service.anchorFromFile(where("User.java:5"), log, Optional.empty(), h2);

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.ENTRY_NOT_FOUND);
        assertThat(result.writtenAt()).isEqualTo(git.sha("h2"));
        assertThat(result.locations().getFirst().resolution()).isInstanceOf(PathResolution.Resolved.class);
        assertThat(placements(result)).containsExactly(Placement.LOST);
        assertThat(result.anchors()).isEmpty();
    }

    @Test
    void anEntryHeadWithNoHistoryInCommonGivesNoAnchor() {
        InMemoryGit withOrphan = InMemoryGit.of(AnchorRepo.spec()
                .commit("orphan", List.of(), java.util.Map.of(USER, "x\n"))
                .build());
        AnchorService orphaned = AnchorService.create(withOrphan, withOrphan, withOrphan);
        List<LogEntry> log = List.of(entry(10, withOrphan.sha("orphan").hex(), row(W1, Disposition.OPEN)));

        WhereAnchors result = orphaned.anchorFromFile(
                where("User.java:5"), log, Optional.empty(), new Heads(withOrphan.sha("h2"), withOrphan.sha("m0")));

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.ENTRY_NOT_FOUND);
        assertThat(result.writtenAt()).isEqualTo(withOrphan.sha("h2"));
        assertThat(placements(result)).containsExactly(Placement.LOST);
        assertThat(result.anchors()).isEmpty();
    }

    @Test
    void anEmptyWhereStillReportsTheBasis() {
        WhereAnchors result = service.anchorFromFile(finding(W1, Optional.empty()), raisedAtH1(), Optional.empty(), h2);

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.LOG_ENTRY);
        assertThat(result.writtenAt()).isEqualTo(git.sha("h1"));
        assertThat(result.locations()).isEmpty();
    }

    @Test
    void viewsSupplyTheLogAndThePreviousFinding() {
        Metadata meta = new Metadata(
                PrNumber.of(101),
                git.sha("h2").hex(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
        Finding current = where("User.java:5-6");
        ReviewFileView file =
                new ReviewFileView(Optional.of(meta), List.of(current), raisedAtH1(), Optional.empty(), List.of());

        // Same Where as before: carried forward from h1
        ReviewFileView same = new ReviewFileView(
                Optional.of(meta), List.of(where("User.java:5-6")), List.of(), Optional.empty(), List.of());
        assertThat(service.anchorFromFile(current, file, Optional.of(same), h2).basis())
                .isEqualTo(WhereAnchors.Basis.LOG_ENTRY);

        // Where rewritten in this run: read at the current head
        ReviewFileView rewritten = new ReviewFileView(
                Optional.of(meta), List.of(where("User.java:1")), List.of(), Optional.empty(), List.of());
        WhereAnchors now = service.anchorFromFile(current, file, Optional.of(rewritten), h2);
        assertThat(now.basis()).isEqualTo(WhereAnchors.Basis.CURRENT_HEAD);
        assertThat(now.anchors().getFirst().quotedText()).isEqualTo("user2\nuser3");

        // The finding was not in the previous file: the log decides
        ReviewFileView without = new ReviewFileView(
                Optional.of(meta),
                List.of(finding(W2, Optional.of("User.java:1"))),
                List.of(),
                Optional.empty(),
                List.of());
        assertThat(service.anchorFromFile(current, file, Optional.of(without), h2)
                        .basis())
                .isEqualTo(WhereAnchors.Basis.LOG_ENTRY);
        assertThat(service.anchorFromFile(current, file, Optional.empty(), h2).basis())
                .isEqualTo(WhereAnchors.Basis.LOG_ENTRY);
    }
}
