package dev.joao.skeptic.app.api.annotations;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.annotation.ResolvedRef.State;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Refs without a quoted hash carried to a head: lines by git's line mapping, symbols and edges through the index.
 * {@code head} changes line 5 of {@code A}. {@code head2} adds two lines at the top of {@code A} and rewrites its
 * line 10. {@code head3} deletes {@code A}. {@code B} never changes.
 */
class RefResolverTest {

    static final String A = "src/a/A.java";
    static final String B = "src/a/B.java";
    static final InMemoryGit GIT = InMemoryGit.of(spec());
    static final CommitSha BASE = GIT.sha("base");
    static final CommitSha HEAD = GIT.sha("head");
    static final CommitSha HEAD2 = GIT.sha("head2");
    static final CommitSha HEAD3 = GIT.sha("head3");

    static final String RUN = "a.A#run()";
    static final String HELPER = "a.A#helper()";
    static final String GONE = "a.A#gone()";
    static final String OLD = "a.A#old()";
    static final String RENAMED = "a.A#renamed(int)";
    static final String PORT_GO = "a.Port#go()";
    static final String IMPL_GO = "a.Impl#go()";

    private static String lines(String prefix, int n) {
        return IntStream.rangeClosed(1, n)
                .mapToObj(i -> prefix + " line " + i + "\n")
                .collect(Collectors.joining());
    }

    private static RepoSpec spec() {
        String a = lines("a", 20);
        String b = lines("b", 10);
        String aHead = a.replace("a line 5\n", "a changed 5\n");
        String aHead2 = "a top 1\na top 2\n" + aHead.replace("a line 10\n", "a rewritten 10\n");
        return RepoSpec.builder()
                .commit("base", List.of(), Map.of(A, a, B, b))
                .commit("head", List.of("base"), Map.of(A, aHead, B, b))
                .commit("head2", List.of("head"), Map.of(A, aHead2, B, b))
                .commit("head3", List.of("head2"), Map.of(B, b))
                .build();
    }

    static InMemoryCodeFacts facts() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        facts.at(HEAD)
                .method(RUN, A, 3, 6)
                .method(HELPER, A, 12, 14)
                .method(GONE, A, 16, 17)
                .method(OLD, A, 18, 19)
                .call(RUN, HELPER, A, 4)
                .call(RUN, GONE, A, 5);
        facts.at(HEAD2)
                .method(RUN, A, 5, 8)
                .method(HELPER, A, 14, 16)
                .method(RENAMED, A, 20, 21)
                .method(IMPL_GO, B, 2, 3)
                .override(IMPL_GO, PORT_GO)
                .call(RUN, HELPER, A, 6)
                .call(RUN, HELPER, A, 7)
                .call(RUN, PORT_GO, A, 8);
        facts.at(BASE).method(RUN, A, 3, 6);
        return facts;
    }

    private final RefResolver resolver = new RefResolver(GIT, GIT, facts());

    private ResolvedRef at(CodeRef ref, CommitSha head) {
        return resolver.resolve(ref, head, BASE, Map.of());
    }

    private static CodeRef lines(CommitSha commit, String path, int start, int end) {
        return CodeRef.lines(commit, Side.HEAD, RepoPath.of(path), LineRange.of(start, end));
    }

    private static CodeRef symbol(CommitSha commit, String id) {
        return CodeRef.symbol(commit, Side.HEAD, SymbolId.of(id));
    }

    // ---------------------------------------------------------------- lines and files

    @Test
    void aRefAtItsTargetCommitIsCurrentAsItIs() {
        CodeRef ref = lines(HEAD2, A, 3, 4);
        assertThat(at(ref, HEAD2)).isEqualTo(ResolvedRef.placed(State.CURRENT, ref, false));
        CodeRef base = CodeRef.lines(BASE, Side.BASE, RepoPath.of(A), LineRange.line(2));
        assertThat(at(base, HEAD2).state())
                .as("a BASE ref sits at the merge-base")
                .isEqualTo(State.CURRENT);
    }

    @Test
    void linesThatAllMapAreUnchangedOrMoved() {
        assertThat(at(lines(HEAD, B, 2, 4), HEAD2))
                .isEqualTo(ResolvedRef.placed(State.UNCHANGED, lines(HEAD2, B, 2, 4), false));
        assertThat(at(lines(HEAD, A, 7, 8), HEAD2))
                .isEqualTo(ResolvedRef.placed(State.MOVED, lines(HEAD2, A, 9, 10), false));
    }

    @Test
    void linesInAChangedHunkAreCodeChangedBetweenTheNearestLinesThatMap() {
        assertThat(at(lines(HEAD, A, 10, 10), HEAD2))
                .isEqualTo(ResolvedRef.placed(State.CODE_CHANGED, lines(HEAD2, A, 12, 12), false));
        assertThat(at(lines(HEAD, A, 9, 11), HEAD2))
                .isEqualTo(ResolvedRef.placed(State.CODE_CHANGED, lines(HEAD2, A, 11, 13), false));
    }

    @Test
    void aGoneFileLosesItsLinesAndTheFileRef() {
        ResolvedRef lost = at(lines(HEAD, A, 7, 8), HEAD3);
        assertThat(lost.state()).isEqualTo(State.LOST);
        assertThat(lost.reason()).contains("The file is gone at " + HEAD3.shortHex());

        CodeRef file = CodeRef.file(HEAD, Side.HEAD, RepoPath.of(A));
        assertThat(at(file, HEAD2))
                .isEqualTo(ResolvedRef.placed(State.UNCHANGED, CodeRef.file(HEAD2, Side.HEAD, RepoPath.of(A)), false));
        assertThat(at(file, HEAD3).state()).isEqualTo(State.LOST);
    }

    @Test
    void aCommitGitDoesNotKnowIsLostNeverAnError() {
        CodeRef unknown = lines(CommitSha.of("e".repeat(40)), A, 1, 1);

        ResolvedRef r = at(unknown, HEAD2);

        assertThat(r.state()).isEqualTo(State.LOST);
        assertThat(r.reason()).contains("Git could not carry the lines to " + HEAD2.shortHex());
    }

    @Test
    void gitResultsAreCachedByRefAndTargetCommit() {
        AtomicInteger calls = new AtomicInteger();
        LineMapper counting = (path, range, from, to) -> {
            calls.incrementAndGet();
            return GIT.map(path, range, from, to);
        };
        RefResolver cached = new RefResolver(counting, GIT, facts());

        cached.resolve(lines(HEAD, A, 7, 8), HEAD2, BASE, Map.of());
        int once = calls.get();
        cached.resolve(lines(HEAD, A, 7, 8), HEAD2, BASE, Map.of());
        cached.resolve(lines(HEAD, A, 7, 8), HEAD3, BASE, Map.of());

        assertThat(once).isEqualTo(1);
        assertThat(calls.get()).as("only the new target commit maps again").isGreaterThan(1);
        int afterHead3 = calls.get();
        cached.resolve(lines(HEAD, A, 7, 8), HEAD3, BASE, Map.of());
        assertThat(calls.get()).isEqualTo(afterHead3);
    }

    // ---------------------------------------------------------------- symbols

    @Test
    void aSymbolIsGivenItsDeclarationAndItsLinesFollowWhenItMoved() {
        assertThat(at(symbol(HEAD2, RUN), HEAD2))
                .isEqualTo(ResolvedRef.placed(
                        State.CURRENT,
                        CodeRef.declaration(HEAD2, Side.HEAD, SymbolId.of(RUN), RepoPath.of(A), LineRange.of(5, 8)),
                        false));
        CodeRef declaredAtHead =
                CodeRef.declaration(HEAD, Side.HEAD, SymbolId.of(RUN), RepoPath.of(A), LineRange.of(3, 6));
        ResolvedRef moved = at(declaredAtHead, HEAD2);
        assertThat(moved.state()).isEqualTo(State.MOVED);
        assertThat(moved.at().orElseThrow().lines()).contains(LineRange.of(5, 8));
        assertThat(at(symbol(HEAD, RUN), HEAD2).state())
                .as("carried by id, no old lines to compare")
                .isEqualTo(State.UNCHANGED);
    }

    @Test
    void aSymbolGoneAtTheHeadIsLostAndOneTheIndexNeverHadIsUnresolved() {
        ResolvedRef gone = at(symbol(HEAD, GONE), HEAD2);
        assertThat(gone.state()).isEqualTo(State.LOST);
        assertThat(gone.reason()).contains("The symbol is gone at " + HEAD2.shortHex());

        ResolvedRef library = at(symbol(HEAD2, "java.util.List#size()"), HEAD2);
        assertThat(library.state()).isEqualTo(State.UNRESOLVED);
        assertThat(library.reason()).contains("The index has no declaration of this symbol");
    }

    @Test
    void anIndexThatIsNotReadyLeavesSymbolsAndEdgesUnresolved() {
        ResolvedRef r = at(symbol(HEAD, RUN), HEAD3);
        assertThat(r.state()).isEqualTo(State.UNRESOLVED);
        assertThat(r.reason()).contains("The index is not ready at " + HEAD3.shortHex());
        assertThat(at(CodeRef.edge(HEAD, Side.HEAD, SymbolId.of(RUN), SymbolId.of(HELPER)), HEAD3)
                        .state())
                .isEqualTo(State.UNRESOLVED);
    }

    @Test
    void aChangedSignatureIsFoundByThePlansRenamedId() {
        ResolvedRef r =
                resolver.resolve(symbol(HEAD, OLD), HEAD2, BASE, Map.of(SymbolId.of(OLD), SymbolId.of(RENAMED)));

        assertThat(r.state()).isEqualTo(State.MOVED);
        assertThat(r.at().orElseThrow())
                .isEqualTo(CodeRef.declaration(
                        HEAD2, Side.HEAD, SymbolId.of(RENAMED), RepoPath.of(A), LineRange.of(20, 21)));
        assertThat(at(symbol(HEAD, OLD), HEAD2).state())
                .as("without the rename")
                .isEqualTo(State.LOST);
    }

    // ---------------------------------------------------------------- edges

    @Test
    void anEdgeIsCarriedToTheCallSiteNearestItsOldSite() {
        CodeRef call =
                CodeRef.call(HEAD, Side.HEAD, SymbolId.of(RUN), SymbolId.of(HELPER), RepoPath.of(A), LineRange.line(4));

        ResolvedRef r = at(call, HEAD2);

        assertThat(r.state()).isEqualTo(State.MOVED);
        assertThat(r.at().orElseThrow())
                .as("line 4 maps to 6, nearer than the call at 7")
                .isEqualTo(CodeRef.call(
                        HEAD2, Side.HEAD, SymbolId.of(RUN), SymbolId.of(HELPER), RepoPath.of(A), LineRange.line(6)));
    }

    @Test
    void anEdgeAtItsCommitIsGivenItsSiteAndOneTheIndexDoesNotHaveIsKept() {
        CodeRef edge = CodeRef.edge(HEAD2, Side.HEAD, SymbolId.of(RUN), SymbolId.of(HELPER));
        ResolvedRef r = at(edge, HEAD2);
        assertThat(r.state()).isEqualTo(State.CURRENT);
        assertThat(r.at().orElseThrow().lines()).contains(LineRange.line(6));

        CodeRef byName = CodeRef.edge(HEAD2, Side.HEAD, SymbolId.of(HELPER), SymbolId.of(RUN));
        assertThat(at(byName, HEAD2)).isEqualTo(ResolvedRef.placed(State.CURRENT, byName, false));
    }

    @Test
    void aCallGoneAtTheHeadIsLost() {
        ResolvedRef r = at(CodeRef.edge(HEAD, Side.HEAD, SymbolId.of(RUN), SymbolId.of(GONE)), HEAD2);

        assertThat(r.state()).isEqualTo(State.LOST);
        assertThat(r.reason()).contains("The call is gone at " + HEAD2.shortHex());
    }

    @Test
    void aCallThroughTheMethodTheCalleeOverridesCounts() {
        ResolvedRef r = at(CodeRef.edge(HEAD, Side.HEAD, SymbolId.of(RUN), SymbolId.of(IMPL_GO)), HEAD2);

        assertThat(r.state()).isEqualTo(State.MOVED);
        assertThat(r.at().orElseThrow().lines()).contains(LineRange.line(8));
        assertThat(r.at().orElseThrow().callee()).contains(SymbolId.of(IMPL_GO));
    }

    @Test
    void inDiffIsLeftToThePage() {
        List<ResolvedRef> all = new ArrayList<>();
        all.add(at(lines(HEAD, A, 7, 8), HEAD2));
        all.add(at(symbol(HEAD2, RUN), HEAD2));
        all.add(at(CodeRef.edge(HEAD2, Side.HEAD, SymbolId.of(RUN), SymbolId.of(HELPER)), HEAD2));
        assertThat(all).extracting(ResolvedRef::inDiff).containsOnly(false);
        assertThat(Optional.of(RefResolver.target(Side.BASE, HEAD2, BASE))).contains(BASE);
    }
}
