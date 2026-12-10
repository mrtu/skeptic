package dev.joao.skeptic.findings.anchors;

import static dev.joao.skeptic.findings.anchors.AnchorRepo.CORE;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.USER;
import static dev.joao.skeptic.findings.anchors.FileOnlyAnchorTest.W1;
import static dev.joao.skeptic.findings.anchors.FileOnlyAnchorTest.finding;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.findings.anchors.LocationResult.Placed;
import dev.joao.skeptic.findings.anchors.LocationResult.Placement;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** A git failure costs the anchors it touches, not the whole call, and each file is read once per call (N2-4). */
class AnchorFailuresTest {
    private final InMemoryGit git = AnchorRepo.git();
    private final Heads h2 = new Heads(git.sha("h2"), git.sha("m0"));

    private List<LogEntry> raisedAtH1() {
        return List.of(new LogEntry(
                LocalDate.of(2026, 1, 10),
                "initial review",
                git.sha("h1").hex(),
                LocalDate.of(2026, 9, 9),
                "Approve",
                List.of(new DispositionRow(W1, Disposition.OPEN, "raised"))));
    }

    private static List<Placement> placements(WhereAnchors result) {
        return result.locations().stream()
                .flatMap(l -> l.lines().stream())
                .map(Placed::placement)
                .toList();
    }

    private Anchor anchor(String commit, String path, LineRange lines, String text) {
        return new Anchor(
                git.sha(commit),
                RepoPath.of(path),
                Side.HEAD,
                lines,
                RemapTest.sha256(text),
                AnchorRole.RELATED,
                false);
    }

    @Test
    void aDiffTooBigForTheEntryHeadGivesLostAnchorsNotAThrow() {
        DiffSource capped = (base, head) -> {
            if (head.equals(git.sha("h1"))) {
                throw new InfrastructureException("diff over the 16 MiB cap");
            }
            return git.diff(base, head);
        };
        AnchorService service = AnchorService.create(git, capped, git);

        WhereAnchors result =
                service.anchorFromFile(finding(W1, Optional.of("User.java:5-6")), raisedAtH1(), Optional.empty(), h2);

        assertThat(result.basis()).isEqualTo(WhereAnchors.Basis.ENTRY_NOT_FOUND);
        assertThat(placements(result)).containsExactly(Placement.LOST);
        assertThat(result.anchors()).isEmpty();
    }

    /**
     * A mapping failure loses the anchors of its pair of commits only: git diffs a pair whole, so a diff that timed
     * out for one anchor would time out for every other of the pair (wave UXb review, F24-4).
     */
    @Test
    void aMappingFailureLosesOnlyTheAnchorsOfItsPair() {
        LineMapper failingFromH1 = (path, lines, from, to) -> {
            if (from.equals(git.sha("h1"))) {
                throw new InfrastructureException("git diff timed out");
            }
            return git.map(path, lines, from, to);
        };
        AnchorService service = AnchorService.create(git, git, failingFromH1);
        Map<String, List<Anchor>> anchors = new LinkedHashMap<>();
        anchors.put("B1", List.of(anchor("h1", CORE, LineRange.of(1, 2), "core1\ncore2")));
        anchors.put("W1", List.of(anchor("m0", USER, LineRange.line(5), "user5")));

        Map<String, List<RemappedAnchor>> out = service.remapAll(anchors, h2);

        assertThat(out.get("B1"))
                .singleElement()
                .satisfies(r -> assertThat(r.status()).isEqualTo(AnchorStatus.LOST));
        assertThat(out.get("W1")).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo(AnchorStatus.MOVED);
            assertThat(r.after().orElseThrow().anchor().lines()).isEqualTo(LineRange.line(8));
        });
    }

    /**
     * Wave UXb review, F24-4: a diff git could not compute was run again for every anchor, eight findings and a diff
     * that times out being eight times 30 seconds under the PR lock. A pair git failed on is not mapped again in the
     * call.
     */
    @Test
    void aMappingGitFailedOnIsNotTriedAgainForThatPair() {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        LineMapper timingOut = (path, lines, from, to) -> {
            calls.incrementAndGet();
            throw new InfrastructureException("git diff timed out");
        };
        AnchorService service = AnchorService.create(git, git, timingOut);
        Map<String, List<Anchor>> anchors = new LinkedHashMap<>();
        for (int i = 1; i <= 8; i++) {
            anchors.put("W" + i, List.of(anchor("h1", USER, LineRange.line(5), "user5")));
        }

        Map<String, List<RemappedAnchor>> out = service.remapAll(anchors, h2);

        assertThat(calls).hasValue(1);
        assertThat(out.values())
                .allSatisfy(list -> assertThat(list).singleElement().satisfies(r -> {
                    assertThat(r.status()).isEqualTo(AnchorStatus.LOST);
                    assertThat(r.lostBecause()).contains(LostBecause.UNMAPPABLE);
                }));
    }

    /**
     * Wave UXb review, F24-3: "since the last review" probed another diff than the mapper ran to tell a changed line
     * from one git could not map, so a mapper over its cap read as CODE_CHANGED. The service says why it lost each
     * anchor.
     */
    @Test
    void aLostAnchorSaysWhetherItsLinesChangedOrGitCouldNotMapThem() {
        AnchorService service = AnchorService.create(git, git, git);

        RemappedAnchor changed = service.remap(anchor("h1", USER, LineRange.line(5), "not what it says"), h2);
        RemappedAnchor unknown = service.remap(
                new Anchor(
                        CommitSha.of("1".repeat(40)),
                        RepoPath.of(USER),
                        Side.HEAD,
                        LineRange.line(5),
                        RemapTest.sha256("user5"),
                        AnchorRole.PRIMARY,
                        false),
                h2);
        RemappedAnchor failed = AnchorService.create(git, git, (path, lines, from, to) -> {
                    throw new InfrastructureException("git diff over the cap");
                })
                .remap(anchor("h1", USER, LineRange.line(5), "user5"), h2);
        RemappedAnchor moved = service.remap(anchor("h1", USER, LineRange.line(5), "user5"), h2);

        assertThat(changed.lostBecause()).contains(LostBecause.NOT_FOUND);
        assertThat(unknown.lostBecause()).as("a commit the clone does not have").contains(LostBecause.UNMAPPABLE);
        assertThat(failed.lostBecause()).contains(LostBecause.UNMAPPABLE);
        assertThat(moved.lostBecause()).isEmpty();
    }

    @Test
    void aBlobReadFailureAtTheTargetLosesTheAnchor() {
        CountingGit failing = new CountingGit(git, git.sha("h2"));
        AnchorService service = AnchorService.create(failing, git, git);

        RemappedAnchor r = service.remap(anchor("h1", USER, LineRange.line(5), "user5"), h2);

        assertThat(r.status()).isEqualTo(AnchorStatus.LOST);
    }

    @Test
    void aBlobReadFailureAtTheEntryHeadLosesTheRanges() {
        CountingGit failing = new CountingGit(git, git.sha("h1"));
        AnchorService service = AnchorService.create(failing, git, git);

        WhereAnchors result = service.anchorFromFile(
                finding(W1, Optional.of("User.java:5, User.java:6")), raisedAtH1(), Optional.empty(), h2);

        assertThat(placements(result)).containsExactly(Placement.LOST, Placement.LOST);
        assertThat(result.anchors()).isEmpty();
    }

    @Test
    void aReadFailureAtTheCurrentHeadCostsOnlyThoseLocations() {
        CountingGit failing = new CountingGit(git, git.sha("h2"));
        AnchorService service = AnchorService.create(failing, git, git);

        WhereAnchors result = service.anchorFromFile(
                finding(W1, Optional.of("docs/Guide.md:1, User.java:2")), List.of(), Optional.empty(), h2);

        // The unchanged file cannot be confirmed, and the changed one cannot be read
        assertThat(result.locations().getFirst().resolution()).isInstanceOf(PathResolution.Absent.class);
        assertThat(result.locations().get(1).resolution()).isInstanceOf(PathResolution.Resolved.class);
        assertThat(placements(result)).containsExactly(Placement.LOST);
        assertThat(result.anchors()).isEmpty();
    }

    @Test
    void aCarriedWhereReadsEachFileOncePerCall() {
        CountingGit counting = new CountingGit(git);
        AnchorService service = AnchorService.create(counting, git, git);

        WhereAnchors result = service.anchorFromFile(
                finding(W1, Optional.of("User.java:5,6,7,9-10")), raisedAtH1(), Optional.empty(), h2);

        assertThat(result.anchors()).hasSize(4);
        assertThat(counting.reads(git.sha("h2"), USER)).isEqualTo(1);
        assertThat(counting.reads(git.sha("h1"), USER)).isEqualTo(1);
    }

    @Test
    void remapAllReadsEachTargetFileOnce() {
        CountingGit counting = new CountingGit(git);
        AnchorService service = AnchorService.create(counting, git, git);
        Map<String, List<Anchor>> anchors = new LinkedHashMap<>();
        anchors.put("W1", List.of(anchor("h1", USER, LineRange.line(5), "user5")));
        anchors.put(
                "W2",
                List.of(
                        anchor("h1", USER, LineRange.line(6), "user6"),
                        anchor("h1", USER, LineRange.line(7), "user7")));

        Map<String, List<RemappedAnchor>> out = service.remapAll(anchors, h2);

        assertThat(out.values().stream().flatMap(List::stream).map(RemappedAnchor::status))
                .containsOnly(AnchorStatus.MOVED);
        assertThat(counting.reads(git.sha("h2"), USER)).isEqualTo(1);
    }

    @Test
    void aListRemapReadsEachTargetFileOnce() {
        CountingGit counting = new CountingGit(git);
        AnchorService service = AnchorService.create(counting, git, git);

        List<RemappedAnchor> out = service.remap(
                List.of(anchor("h1", USER, LineRange.line(5), "user5"), anchor("h1", USER, LineRange.line(6), "user6")),
                h2);

        assertThat(out).extracting(RemappedAnchor::status).containsOnly(AnchorStatus.MOVED);
        assertThat(counting.reads(git.sha("h2"), USER)).isEqualTo(1);
    }

    /** Counts blob reads, and fails every read at one commit when asked to. */
    private static final class CountingGit implements GitObjects {
        private final InMemoryGit git;
        private final Optional<CommitSha> failAt;
        private final List<String> reads = new ArrayList<>();

        CountingGit(InMemoryGit git) {
            this.git = git;
            this.failAt = Optional.empty();
        }

        CountingGit(InMemoryGit git, CommitSha failAt) {
            this.git = git;
            this.failAt = Optional.of(failAt);
        }

        long reads(CommitSha commit, String path) {
            return reads.stream()
                    .filter(r -> r.equals(commit.hex() + ":" + path))
                    .count();
        }

        @Override
        public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
            if (failAt.isPresent() && failAt.get().equals(commit)) {
                throw new InfrastructureException("cat-file died");
            }
            reads.add(commit.hex() + ":" + path.value());
            return git.blob(commit, path);
        }

        @Override
        public OptionalLong blobSize(CommitSha commit, RepoPath path) {
            if (failAt.isPresent() && failAt.get().equals(commit)) {
                throw new InfrastructureException("cat-file died");
            }
            return git.blobSize(commit, path);
        }

        @Override
        public Optional<CommitSha> resolve(String ref) {
            return git.resolve(ref);
        }

        @Override
        public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
            return git.mergeBase(a, b);
        }

        @Override
        public List<RepoPath> files(CommitSha commit, String glob) {
            return git.files(commit, glob);
        }

        @Override
        public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
            return git.isAncestor(ancestor, descendant);
        }

        @Override
        public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
            return git.grep(commit, pattern, pathGlob, limit);
        }

        @Override
        public List<dev.joao.skeptic.core.git.LogEntry> log(CommitSha commit, RepoPath path, int limit) {
            return git.log(commit, path, limit);
        }

        @Override
        public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
            return git.blame(commit, path, lines);
        }
    }
}
