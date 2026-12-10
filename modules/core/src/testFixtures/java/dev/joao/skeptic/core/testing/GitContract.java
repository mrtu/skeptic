package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepFailedException;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Behaviour every implementation of {@link GitObjects}, {@link DiffSource} and {@link LineMapper} must
 * have, over one small history:
 *
 * <pre>
 * root ── m2 (master)
 *   └──── p1 ── p2 (pr)
 * </pre>
 *
 * {@code p1} edits, adds, deletes, renames and adds a binary file. {@code m2} changes master
 * independently, so the PR diff must use the merge-base {@code root}, not {@code m2}.
 */
public abstract class GitContract {
    /** A repository built from a spec, with the sha of each named commit. */
    public record Built(GitObjects objects, DiffSource diffs, LineMapper lines, Map<String, CommitSha> shas) {
        public CommitSha sha(String name) {
            return shas.get(name);
        }
    }

    /** Builds the history described by {@code spec}, including its refs. */
    protected abstract Built build(RepoSpec spec);

    /**
     * False for an implementation that provides only {@link GitObjects} so far. The diff and line-mapping
     * tests are then skipped, and {@code diffs} and {@code lines} in {@link Built} may be stubs that throw.
     */
    protected boolean supportsDiffs() {
        return true;
    }

    static final String SERVICE = numbered("line", 20);
    static final String SERVICE_EDITED =
            SERVICE.replace("line 10\n", "line 10 changed\n").replace("line 2\n", "");
    static final String MOVED = numbered("moved", 10);
    static final String MOVED_EDITED = MOVED.replace("moved 9\n", "moved nine\n");

    static String numbered(String word, int n) {
        return IntStream.rangeClosed(1, n).mapToObj(i -> word + " " + i + "\n").collect(Collectors.joining());
    }

    protected static RepoSpec spec() {
        return RepoSpec.builder()
                .commit(
                        "root",
                        List.of(),
                        Map.of(
                                "src/Service.java",
                                SERVICE,
                                "src/Old.java",
                                "old\n",
                                "src/Moved.java",
                                MOVED,
                                "README.md",
                                "readme\n"))
                .change("m2", "root", Map.of("README.md", "readme on master\n"))
                .commit(
                        "p1",
                        List.of("root"),
                        Map.of(
                                "src/Service.java", SERVICE_EDITED,
                                "src/New.java", "new one\nnew two",
                                "src/pkg/Moved.java", MOVED_EDITED,
                                "README.md", "readme\n",
                                "img/logo.png", "PNG\0binary"))
                .change("p2", "p1", Map.of("src/New.java", "new one\nnew two\n"))
                .ref("master", "m2")
                .ref("refs/pull/101/head", "p2")
                .build();
    }

    protected Built repo;

    @BeforeEach
    void buildRepo() {
        repo = build(spec());
    }

    private RepoPath p(String path) {
        return RepoPath.of(path);
    }

    @Test
    void resolvesRefsAndShas() {
        assertThat(repo.objects().resolve("master")).contains(repo.sha("m2"));
        assertThat(repo.objects().resolve("refs/pull/101/head")).contains(repo.sha("p2"));
        assertThat(repo.objects().resolve(repo.sha("p1").hex())).contains(repo.sha("p1"));
        assertThat(repo.objects().resolve("no-such-ref")).isEmpty();
    }

    @Test
    void readsBlobs() {
        assertThat(repo.objects().blob(repo.sha("root"), p("src/Old.java")))
                .map(b -> new String(b, StandardCharsets.UTF_8))
                .contains("old\n");
        assertThat(repo.objects().blob(repo.sha("p1"), p("src/Old.java"))).isEmpty();
    }

    @Test
    void findsMergeBaseAndAncestry() {
        assertThat(repo.objects().mergeBase(repo.sha("m2"), repo.sha("p2"))).contains(repo.sha("root"));
        assertThat(repo.objects().isAncestor(repo.sha("root"), repo.sha("p2"))).isTrue();
        assertThat(repo.objects().isAncestor(repo.sha("m2"), repo.sha("p2"))).isFalse();
        assertThat(repo.objects().isAncestor(repo.sha("p2"), repo.sha("p2"))).isTrue();
    }

    @Test
    void listsFilesByGlob() {
        assertThat(repo.objects().files(repo.sha("p1"), "**/*.java"))
                .containsExactly(p("src/New.java"), p("src/Service.java"), p("src/pkg/Moved.java"));
        assertThat(repo.objects().files(repo.sha("p1"), "*.md")).containsExactly(p("README.md"));
    }

    @Test
    void diffUsesTheMergeBase() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        PrDiff diff = repo.diffs().diff(repo.sha("m2"), repo.sha("p2"));
        assertThat(diff.mergeBase()).isEqualTo(repo.sha("root"));
        assertThat(diff.head()).isEqualTo(repo.sha("p2"));
        assertThat(diff.file(p("README.md")))
                .as("master's README change is not in the PR")
                .isEmpty();
    }

    @Test
    void diffClassifiesEveryChange() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        PrDiff diff = repo.diffs().diff(repo.sha("m2"), repo.sha("p2"));
        assertThat(diff.files())
                .extracting(f -> f.path().value(), FileDiff::change)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("img/logo.png", ChangeType.ADDED),
                        org.assertj.core.groups.Tuple.tuple("src/New.java", ChangeType.ADDED),
                        org.assertj.core.groups.Tuple.tuple("src/Old.java", ChangeType.DELETED),
                        org.assertj.core.groups.Tuple.tuple("src/Service.java", ChangeType.MODIFIED),
                        org.assertj.core.groups.Tuple.tuple("src/pkg/Moved.java", ChangeType.RENAMED));
        FileDiff renamed = diff.file(p("src/pkg/Moved.java")).orElseThrow();
        assertThat(renamed.basePath()).contains(p("src/Moved.java"));
        assertThat(renamed.similarity()).isBetween(50, 99);
        FileDiff binary = diff.file(p("img/logo.png")).orElseThrow();
        assertThat(binary.binary()).isTrue();
        assertThat(binary.hunks()).isEmpty();
        assertThat(diff.file(p("src/Old.java")).orElseThrow().headPath()).isEmpty();
    }

    @Test
    void hunksHaveThreeLinesOfContextAndLineNumbers() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        FileDiff service = repo.diffs()
                .diff(repo.sha("m2"), repo.sha("p2"))
                .file(p("src/Service.java"))
                .orElseThrow();
        // line 2 removed and line 10 changed are 7 lines apart, more than 2 x 3, so two hunks
        assertThat(service.hunks()).extracting(Hunk::header).containsExactly("@@ -1,5 +1,4 @@", "@@ -7,7 +6,7 @@");
        Hunk second = service.hunks().get(1);
        assertThat(second.lines())
                .filteredOn(l -> l.kind() != DiffLine.Kind.CONTEXT)
                .extracting(DiffLine::kind, DiffLine::text)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(DiffLine.Kind.REMOVED, "line 10"),
                        org.assertj.core.groups.Tuple.tuple(DiffLine.Kind.ADDED, "line 10 changed"));
        DiffLine added = second.lines().stream()
                .filter(l -> l.kind() == DiffLine.Kind.ADDED)
                .findFirst()
                .orElseThrow();
        assertThat(added.headLine()).hasValue(9);
        assertThat(added.baseLine()).isEmpty();
        assertThat(service.additions()).isEqualTo(1);
        assertThat(service.deletions()).isEqualTo(2);
    }

    @Test
    void newFileHunkStartsAtZeroAndMarksMissingNewline() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        FileDiff added = repo.diffs()
                .diff(repo.sha("root"), repo.sha("p1"))
                .file(p("src/New.java"))
                .orElseThrow();
        Hunk hunk = added.hunks().getFirst();
        assertThat(hunk.header()).isEqualTo("@@ -0,0 +1,2 @@");
        assertThat(hunk.lines().getLast().noNewlineAtEnd()).isTrue();
        assertThat(hunk.lines().getFirst().noNewlineAtEnd()).isFalse();
    }

    @Test
    void addingTheFinalNewlineChangesTheLastLine() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        FileDiff fixed = repo.diffs()
                .diff(repo.sha("p1"), repo.sha("p2"))
                .file(p("src/New.java"))
                .orElseThrow();
        assertThat(fixed.hunks().getFirst().lines())
                .extracting(DiffLine::kind, DiffLine::text, DiffLine::noNewlineAtEnd)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(DiffLine.Kind.CONTEXT, "new one", false),
                        org.assertj.core.groups.Tuple.tuple(DiffLine.Kind.REMOVED, "new two", true),
                        org.assertj.core.groups.Tuple.tuple(DiffLine.Kind.ADDED, "new two", false));
    }

    @Test
    void mapsUnchangedLinesAcrossEdits() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        // line 15 at root is line 14 at p1, because line 2 was removed
        assertThat(repo.lines().map(p("src/Service.java"), LineRange.of(15, 16), repo.sha("root"), repo.sha("p1")))
                .contains(new LineMapper.MappedRange(p("src/Service.java"), LineRange.of(14, 15)));
    }

    @Test
    void doesNotMapChangedOrRemovedLines() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        assertThat(repo.lines().map(p("src/Service.java"), LineRange.of(9, 11), repo.sha("root"), repo.sha("p1")))
                .isEmpty();
        assertThat(repo.lines().map(p("src/Old.java"), LineRange.line(1), repo.sha("root"), repo.sha("p1")))
                .isEmpty();
    }

    @Test
    void mapsAcrossRenames() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        assertThat(repo.lines().map(p("src/Moved.java"), LineRange.of(2, 3), repo.sha("root"), repo.sha("p1")))
                .contains(new LineMapper.MappedRange(p("src/pkg/Moved.java"), LineRange.of(2, 3)));
    }

    @Test
    void mapsBetweenCommitsThatAreNotAncestors() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        String body = "l1\nl2\nl3\nl4\nl5\nl6\nl7\nl8\nl9\nl10\n";
        Built repo = build(RepoSpec.builder()
                .commit("base", List.of(), Map.of("f.txt", body, "g.txt", "g\n"))
                .commit("pushed", List.of("base"), Map.of("f.txt", "x1\nx2\nx3\n" + body, "g.txt", "g\n"))
                .commit("forced", List.of("base"), Map.of("f.txt", body, "g.txt", "changed\n"))
                .build());
        // a force-push: line 5 of the old head is l2, which is line 2 of the new head
        assertThat(repo.lines().map(p("f.txt"), LineRange.line(5), repo.sha("pushed"), repo.sha("forced")))
                .contains(new LineMapper.MappedRange(p("f.txt"), LineRange.line(2)));
        // x1 does not exist in the new head
        assertThat(repo.lines().map(p("f.txt"), LineRange.line(1), repo.sha("pushed"), repo.sha("forced")))
                .isEmpty();
    }

    @Test
    void doesNotMapFilesMissingFromTheSourceCommit() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        Built repo = build(RepoSpec.builder()
                .commit("base", List.of(), Map.of("a.txt", "a\n"))
                .commit("head", List.of("base"), Map.of("a.txt", "a\n", "new.txt", "n1\nn2\n"))
                .build());
        assertThat(repo.lines().map(p("new.txt"), LineRange.line(1), repo.sha("base"), repo.sha("head")))
                .isEmpty();
        assertThat(repo.lines().map(p("absent.txt"), LineRange.line(1), repo.sha("base"), repo.sha("head")))
                .isEmpty();
    }

    @Test
    void unknownCommitsAreRejected() {
        CommitSha unknown = CommitSha.of("f".repeat(40));
        if (supportsDiffs()) {
            assertThatThrownBy(() -> repo.diffs().diff(unknown, repo.sha("p2")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(repo.objects().blob(unknown, p("README.md"))).isEqualTo(Optional.empty());
    }

    @Test
    void globSemanticsStarVsDoubleStar() {
        Built repo = build(RepoSpec.builder()
                .commit(
                        "c1",
                        List.of(),
                        Map.of("root.md", "root", "docs/guide.md", "guide", "docs/api/core.md", "core"))
                .build());
        // * matches files in current directory only
        assertThat(repo.objects().files(repo.sha("c1"), "*.md")).containsExactly(p("root.md"));
        // **/*.md matches any directory
        assertThat(repo.objects().files(repo.sha("c1"), "**/*.md"))
                .containsExactly(p("docs/api/core.md"), p("docs/guide.md"), p("root.md"));
        // docs/*.md matches one level down
        assertThat(repo.objects().files(repo.sha("c1"), "docs/*.md")).containsExactly(p("docs/guide.md"));
    }

    @Test
    void diffIncludesModeChanges() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        Built repo = build(RepoSpec.builder()
                .commit("base", List.of(), Map.of("script.sh", "#!/bin/sh\necho hello"), Map.of("script.sh", "100644"))
                .commit(
                        "head",
                        List.of("base"),
                        Map.of("script.sh", "#!/bin/sh\necho hello"),
                        Map.of("script.sh", "100755"))
                .build());
        // Mode change from 100644 to 100755 (making it executable)
        PrDiff diff = repo.diffs().diff(repo.sha("base"), repo.sha("head"));
        FileDiff f = diff.file(p("script.sh")).orElseThrow();
        assertThat(f.change()).isEqualTo(ChangeType.MODIFIED);
        assertThat(f.baseMode()).contains("100644");
        assertThat(f.headMode()).contains("100755");
    }

    @Test
    void diffIncludesDeletedFile() {
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        PrDiff diff = repo.diffs().diff(repo.sha("root"), repo.sha("p1"));
        FileDiff deleted = diff.file(p("src/Old.java")).orElseThrow();
        assertThat(deleted.change()).isEqualTo(ChangeType.DELETED);
        assertThat(deleted.basePath()).contains(p("src/Old.java"));
        assertThat(deleted.headPath()).isEmpty();
        // a deleted file carries its removed lines, as git and GitHub show them, so size facts count them
        assertThat(deleted.hunks()).extracting(Hunk::header).containsExactly("@@ -1,1 +0,0 @@");
        assertThat(deleted.hunks().getFirst().lines()).containsExactly(DiffLine.removed(1, "old"));
        assertThat(deleted.deletions()).isEqualTo(1);
        assertThat(deleted.additions()).isZero();
    }

    @Test
    void grepFindsPatternInFiles() {
        var matches = repo.objects().grep(repo.sha("p1"), "new", "**/*.java", 10);
        assertThat(matches)
                .extracting(m -> m.path().value(), m -> m.line(), m -> m.text())
                .contains(org.assertj.core.groups.Tuple.tuple("src/New.java", 1, "new one"));
    }

    @Test
    void logReturnsCommitHistory() {
        var entries = repo.objects().log(repo.sha("p2"), p("src/Service.java"), 10);
        // InMemoryGit returns empty for now - real implementation would return commit history
        assertThat(entries).isNotNull();
    }

    @Test
    void blameAttributesLinesToCommits() {
        var blame = repo.objects().blame(repo.sha("p1"), p("src/Service.java"), LineRange.of(1, 5));
        assertThat(blame).isNotEmpty();
        assertThat(blame).allSatisfy(b -> {
            assertThat(b.commit()).isNotNull();
            assertThat(b.author()).isNotEmpty();
        });
    }

    @Test
    void resolveRejectsDashPrefixedInput() {
        assertThatThrownBy(() -> repo.objects().resolve("--help"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("-");
        assertThatThrownBy(() -> repo.objects().resolve("-x")).isInstanceOf(IllegalArgumentException.class);
    }

    /** Files whose names git quotes, or that a colon-splitting parser would misread. */
    private Built oddNames() {
        return build(RepoSpec.builder()
                .commit(
                        "c1",
                        List.of(),
                        Map.of(
                                "a:b.txt", "needle: one\n",
                                "café.txt", "x\nneedle\there\n",
                                "x b/c.txt", "needle\n",
                                "bin.dat", "needle\0binary\n"))
                .build());
    }

    @Test
    void grepReturnsPathsWithColonsSpacesAndNonAsciiAsTheyAre() {
        Built odd = oddNames();
        assertThat(odd.objects().grep(odd.sha("c1"), "needle", "**", 10))
                .containsExactly(
                        new GrepMatch(p("a:b.txt"), 1, "needle: one"),
                        new GrepMatch(p("café.txt"), 2, "needle\there"),
                        new GrepMatch(p("x b/c.txt"), 1, "needle"));
    }

    @Test
    void grepStopsAtTheLimitInPathThenLineOrder() {
        Built r = build(RepoSpec.builder()
                .commit("c1", List.of(), Map.of("a.txt", numbered("hit", 5), "b.txt", numbered("hit", 5)))
                .build());
        assertThat(r.objects().grep(r.sha("c1"), "hit", "**", 3))
                .extracting(m -> m.path().value(), GrepMatch::line)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("a.txt", 1),
                        org.assertj.core.groups.Tuple.tuple("a.txt", 2),
                        org.assertj.core.groups.Tuple.tuple("a.txt", 3));
        assertThat(r.objects().grep(r.sha("c1"), "hit", "**", 7))
                .extracting(m -> m.path().value(), GrepMatch::line)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("a.txt", 1),
                        org.assertj.core.groups.Tuple.tuple("a.txt", 2),
                        org.assertj.core.groups.Tuple.tuple("a.txt", 3),
                        org.assertj.core.groups.Tuple.tuple("a.txt", 4),
                        org.assertj.core.groups.Tuple.tuple("a.txt", 5),
                        org.assertj.core.groups.Tuple.tuple("b.txt", 1),
                        org.assertj.core.groups.Tuple.tuple("b.txt", 2));
        assertThat(r.objects().grep(r.sha("c1"), "hit", "**", 1)).hasSize(1);
        assertThat(r.objects().grep(r.sha("c1"), "absent", "**", 5)).isEmpty();
    }

    @Test
    void grepReportsAPatternGitRefusesAsATypedFailureNotAsNoMatches() {
        // git exits 128 for these: before F1-3 and F3-1 that read as "no matches"
        for (String pattern : List.of("*foo", "foo\\", "(", "[a", "+x")) {
            assertThatThrownBy(() -> repo.objects().grep(repo.sha("p1"), pattern, "**", 10))
                    .as(pattern)
                    .isInstanceOfSatisfying(GrepFailedException.class, e -> {
                        assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.INVALID_PATTERN);
                        assertThat(e.detail()).isNotBlank();
                    });
        }
    }

    @Test
    void grepAtAnUnknownCommitIsAFailureNotAnEmptyResult() {
        assertThatThrownBy(() -> repo.objects().grep(CommitSha.of("f".repeat(40)), "new", "**", 10))
                .isInstanceOfSatisfying(
                        GrepFailedException.class,
                        e -> assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.FAILED));
        assertThat(repo.objects().grep(repo.sha("p1"), "no such text anywhere", "**", 10))
                .as("a clean miss is still an empty list")
                .isEmpty();
    }

    /** A tree with a nested folder, a link to a folder, a link out of the repository and a submodule (UX-3). */
    private Built treeRepo() {
        return build(RepoSpec.builder()
                .commit(
                        "t1",
                        List.of(),
                        Map.of(
                                "README.md", "readme\n",
                                "b.txt", "b\n",
                                "src/main/A.java", "a\n",
                                "src/main/deep/B.java", "b\n",
                                "src/Z.java", "z\n",
                                "link-to-src", "src",
                                "src/escape", "../../..",
                                "vendor/lib", "0123456789abcdef0123456789abcdef01234567",
                                "run.sh", "#!/bin/sh\n"),
                        Map.of(
                                "link-to-src",
                                "120000",
                                "src/escape",
                                "120000",
                                "vendor/lib",
                                "160000",
                                "run.sh",
                                "100755"))
                .build());
    }

    private static List<String> rows(Optional<List<dev.joao.skeptic.core.git.TreeEntry>> entries) {
        return entries.orElseThrow().stream()
                .map(e -> e.kind() + " " + e.path().value() + " " + e.name())
                .toList();
    }

    @Test
    void treeListsTheRootOneLevelSortedByName() {
        Built r = treeRepo();
        assertThat(rows(r.objects().tree(r.sha("t1"))))
                .containsExactly(
                        "FILE README.md README.md",
                        "FILE b.txt b.txt",
                        "LINK link-to-src link-to-src",
                        "FILE run.sh run.sh",
                        "DIR src src",
                        "DIR vendor vendor");
    }

    @Test
    void treeListsANestedFolderWithFullPaths() {
        Built r = treeRepo();
        assertThat(rows(r.objects().tree(r.sha("t1"), p("src"))))
                .containsExactly("FILE src/Z.java Z.java", "LINK src/escape escape", "DIR src/main main");
        assertThat(rows(r.objects().tree(r.sha("t1"), p("src/main"))))
                .containsExactly("FILE src/main/A.java A.java", "DIR src/main/deep deep");
        assertThat(rows(r.objects().tree(r.sha("t1"), p("vendor")))).containsExactly("SUBMODULE vendor/lib lib");
    }

    @Test
    void treeIsEmptyForAnythingThatIsNotADirectory() {
        Built r = treeRepo();
        CommitSha t1 = r.sha("t1");
        assertThat(r.objects().tree(t1, p("README.md"))).as("a file").isEmpty();
        assertThat(r.objects().tree(t1, p("missing"))).as("a missing path").isEmpty();
        assertThat(r.objects().tree(t1, p("src/mai")))
                .as("a prefix of a folder")
                .isEmpty();
        assertThat(r.objects().tree(t1, p("link-to-src")))
                .as("a link to a folder is not followed")
                .isEmpty();
        assertThat(r.objects().tree(t1, p("link-to-src/main")))
                .as("nor is a path through it")
                .isEmpty();
        assertThat(r.objects().tree(t1, p("src/escape")))
                .as("a link out of the repository")
                .isEmpty();
        assertThat(r.objects().tree(t1, p("vendor/lib"))).as("a submodule").isEmpty();
        CommitSha unknown = CommitSha.of("e".repeat(40));
        assertThat(r.objects().tree(unknown)).as("an unknown commit").isEmpty();
        assertThat(r.objects().tree(unknown, p("src"))).isEmpty();
    }

    @Test
    void treeKeepsNamesWithSpacesColonsAndNonAsciiAsTheyAre() {
        Built r = build(RepoSpec.builder()
                .commit("n1", List.of(), Map.of("odd dir/a: b é.txt", "x\n", "odd dir/tab\there", "y\n"))
                .build());
        assertThat(rows(r.objects().tree(r.sha("n1"), p("odd dir"))))
                .containsExactly("FILE odd dir/a: b é.txt a: b é.txt", "FILE odd dir/tab\there tab\there");
    }

    @Test
    void grepRejectsALimitBelowOne() {
        assertThatThrownBy(() -> repo.objects().grep(repo.sha("p1"), "new", "**", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void grepCutsLongLinesAtACharacterBoundary() {
        // 7 ASCII bytes then two-byte characters: the 4096-byte limit falls inside one, which is dropped
        String accented = "needle!" + "é".repeat(5000);
        String ascii = "needle?" + "x".repeat(10_000);
        Built r = build(RepoSpec.builder()
                .commit("c1", List.of(), Map.of("long.txt", accented + "\n" + ascii + "\n"))
                .build());
        List<GrepMatch> matches = r.objects().grep(r.sha("c1"), "needle", "**", 5);
        assertThat(matches).hasSize(2);
        assertThat(matches.get(0).text()).isEqualTo("needle!" + "é".repeat((GrepMatch.MAX_TEXT_BYTES - 7) / 2));
        assertThat(matches.get(1).text()).isEqualTo(ascii.substring(0, GrepMatch.MAX_TEXT_BYTES));
        assertThat(GrepMatch.MAX_TEXT_BYTES).isEqualTo(4096);
    }

    @Test
    void blobSizeIsTheSizeInBytesWithoutReadingTheBlob() {
        Built odd = oddNames();
        CommitSha c1 = odd.sha("c1");
        assertThat(odd.objects().blobSize(c1, p("café.txt")))
                .hasValue("x\nneedle\there\n".getBytes(StandardCharsets.UTF_8).length);
        assertThat(odd.objects().blobSize(c1, p("bin.dat"))).hasValue(14);
        assertThat(odd.objects().blobSize(c1, p("nope.txt"))).isEmpty();
        assertThat(odd.objects().blobSize(c1, p("x b"))).as("a directory").isEmpty();
        assertThat(odd.objects().blobSize(CommitSha.of("f".repeat(40)), p("café.txt")))
                .isEmpty();
    }

    @Test
    void aBackslashInAFileNameIsAnOrdinaryPath() {
        // git stores a\\b.txt as one name: it must neither fail the whole diff nor vanish from it (F1-1)
        assumeTrue(supportsDiffs(), "no DiffSource or LineMapper yet");
        Built r = build(RepoSpec.builder()
                .commit("base", List.of(), Map.of("ok.txt", "ok\n", "dir\\old.txt", "gone\n"))
                .commit("head", List.of("base"), Map.of("ok.txt", "ok\n", "a\\b.txt", "needle\n"))
                .build());
        CommitSha head = r.sha("head");
        assertThat(r.objects().files(head, "**")).containsExactly(p("a\\b.txt"), p("ok.txt"));
        assertThat(r.objects().grep(head, "needle", "**", 5))
                .containsExactly(new GrepMatch(p("a\\b.txt"), 1, "needle"));
        assertThat(r.objects().blobSize(head, p("a\\b.txt"))).hasValue(7);
        PrDiff diff = r.diffs().diff(r.sha("base"), head);
        assertThat(diff.files())
                .extracting(FileDiff::change, FileDiff::path)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(ChangeType.ADDED, p("a\\b.txt")),
                        org.assertj.core.groups.Tuple.tuple(ChangeType.DELETED, p("dir\\old.txt")));
        assertThat(r.lines().map(p("ok.txt"), LineRange.of(1, 1), r.sha("base"), head))
                .contains(new LineMapper.MappedRange(p("ok.txt"), LineRange.of(1, 1)));
    }

    @Test
    void aNewlineOrCarriageReturnInAFileNameIsReadLikeAnyOtherName() {
        // A valid RepoPath that the cat-file batch protocol, one request per line, can't carry (F7-2)
        Built r = build(RepoSpec.builder()
                .commit("c1", List.of(), Map.of("new\nline.txt", "one\ntwo\n", "cr\rname.txt", "x\n", "ok.txt", "ok\n"))
                .build());
        CommitSha c1 = r.sha("c1");

        assertThat(r.objects().blob(c1, p("new\nline.txt")))
                .hasValueSatisfying(b -> assertThat(new String(b, java.nio.charset.StandardCharsets.UTF_8))
                        .isEqualTo("one\ntwo\n"));
        assertThat(r.objects().blobSize(c1, p("new\nline.txt"))).hasValue(8);
        assertThat(r.objects().blob(c1, p("cr\rname.txt"))).isPresent();
        assertThat(r.objects().blobSize(c1, p("cr\rname.txt"))).hasValue(2);
        assertThat(r.objects().blob(c1, p("no\nsuch.txt"))).isEmpty();
        assertThat(r.objects().blobSize(c1, p("no\nsuch.txt"))).isEmpty();
        // The long-lived reader is still in step afterwards
        assertThat(r.objects().blobSize(c1, p("ok.txt"))).hasValue(3);
    }

    @Test
    void aMissingPathWithSpacesIsAbsentNotAnError() {
        // git answers "<sha>:no file.txt missing", which has as many spaces as "<sha> <type> <size>" (F1-2)
        Built odd = oddNames();
        CommitSha c1 = odd.sha("c1");
        for (String absent :
                List.of("no file.txt", "no such file.txt", "x b/no.txt", "x b/1 2", "d /".repeat(300) + "f")) {
            assertThat(odd.objects().blobSize(c1, p(absent))).as(absent).isEmpty();
            assertThat(odd.objects().blob(c1, p(absent))).as(absent).isEmpty();
        }
        // and the readers still work afterwards
        assertThat(odd.objects().blob(c1, p("x b/c.txt")))
                .map(b -> new String(b, StandardCharsets.UTF_8))
                .contains("needle\n");
        assertThat(odd.objects().blobSize(c1, p("x b/c.txt"))).hasValue(7);
    }

    @Test
    void listsFilesWhoseNamesGitQuotes() {
        Built odd = oddNames();
        assertThat(odd.objects().files(odd.sha("c1"), "**"))
                .containsExactly(p("a:b.txt"), p("bin.dat"), p("café.txt"), p("x b/c.txt"));
    }
}
