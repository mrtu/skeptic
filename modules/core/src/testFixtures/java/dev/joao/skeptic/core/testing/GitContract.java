package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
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
        PrDiff diff = repo.diffs().diff(repo.sha("m2"), repo.sha("p2"));
        assertThat(diff.mergeBase()).isEqualTo(repo.sha("root"));
        assertThat(diff.head()).isEqualTo(repo.sha("p2"));
        assertThat(diff.file(p("README.md")))
                .as("master's README change is not in the PR")
                .isEmpty();
    }

    @Test
    void diffClassifiesEveryChange() {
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
        // line 15 at root is line 14 at p1, because line 2 was removed
        assertThat(repo.lines().map(p("src/Service.java"), LineRange.of(15, 16), repo.sha("root"), repo.sha("p1")))
                .contains(new LineMapper.MappedRange(p("src/Service.java"), LineRange.of(14, 15)));
    }

    @Test
    void doesNotMapChangedOrRemovedLines() {
        assertThat(repo.lines().map(p("src/Service.java"), LineRange.of(9, 11), repo.sha("root"), repo.sha("p1")))
                .isEmpty();
        assertThat(repo.lines().map(p("src/Old.java"), LineRange.line(1), repo.sha("root"), repo.sha("p1")))
                .isEmpty();
    }

    @Test
    void mapsAcrossRenames() {
        assertThat(repo.lines().map(p("src/Moved.java"), LineRange.of(2, 3), repo.sha("root"), repo.sha("p1")))
                .contains(new LineMapper.MappedRange(p("src/pkg/Moved.java"), LineRange.of(2, 3)));
    }

    @Test
    void unknownCommitsAreRejected() {
        CommitSha unknown = CommitSha.of("f".repeat(40));
        assertThatThrownBy(() -> repo.diffs().diff(unknown, repo.sha("p2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(repo.objects().blob(unknown, p("README.md"))).isEqualTo(Optional.empty());
    }
}
