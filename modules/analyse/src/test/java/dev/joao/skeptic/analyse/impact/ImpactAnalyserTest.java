package dev.joao.skeptic.analyse.impact;

import static dev.joao.skeptic.analyse.impact.PrFixture.entry;
import static dev.joao.skeptic.analyse.impact.PrFixture.site;
import static dev.joao.skeptic.analyse.impact.PrFixture.src;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.ReferenceResult;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryOverlay;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Impact per element (DESIGN §6.4), with the answers an index that could not answer gives. */
class ImpactAnalyserTest {
    static final String PATH = "src/main/java/a/service/Svc.java";
    static final String RUN = "a.service.Svc#run()";
    static final String WORK = "a.service.Svc#work()";
    static final String GONE = "a.service.Svc#gone()";
    static final SymbolId WORK_ID = SymbolId.of(WORK);
    static final String API = "src/main/java/a/graphql/Api.java";

    static PrFixture pr() {
        return new PrFixture(
                        Map.of(
                                PATH,
                                src(
                                        "package a.service;",
                                        "",
                                        "public class Svc {",
                                        "    public void run() {",
                                        "        work();",
                                        "    }",
                                        "",
                                        "    public void work() {",
                                        "        int x = 1;",
                                        "    }",
                                        "",
                                        "    public void gone() {",
                                        "        int y = 2;",
                                        "    }",
                                        "}")),
                        Map.of(
                                PATH,
                                src(
                                        "package a.service;",
                                        "",
                                        "public class Svc {",
                                        "    public void run() {",
                                        "        work();",
                                        "    }",
                                        "",
                                        "    public void work() {",
                                        "        int x = 2;",
                                        "    }",
                                        "}")))
                .ready()
                .modified(SymbolKind.METHOD, WORK, PATH, "void work()", ChangeKind.BODY)
                .removed(SymbolKind.METHOD, GONE, PATH, "void gone()");
    }

    static ImpactReport analyse(PrFixture pr) {
        return new ImpactAnalyser().analyse(pr.changes(), pr.facts, pr.intel, Optional.empty());
    }

    static SymbolImpact work(ImpactReport report) {
        return report.of(WORK_ID).orElseThrow();
    }

    static final CrossCutting SYNC = new CrossCutting(
            SymbolId.of("a.graphql.Common#sync(a.Fetcher)"),
            CrossCutting.Kind.GRAPHQL_WRAPPER,
            571,
            Set.of(EntryPointKind.GRAPHQL_FIELD),
            List.of(entry("a.graphql.Api#field()", EntryPointKind.GRAPHQL_FIELD, "GraphQL field Experiment.org")),
            "wraps 571 fetchers");

    @Test
    void callersAreSearchedEightDeepWithDispatchMarkedVia() {
        PrFixture pr = pr();
        CallSite direct = site(RUN, WORK, PATH, 5, 1);
        CallSite dispatch =
                site("a.impl.Impl#call()", WORK, PATH, 9, 1, Confidence.DISPATCH, Optional.of("a.Iface#call()"));
        CallSite deep = site("a.graphql.Api#get()", RUN, API, 3, 8);
        CallSite tooDeep = site("a.Main#main()", "a.graphql.Api#get()", API, 1, 9);
        pr.intel.callers(WORK_ID, List.of(direct, dispatch, deep, tooDeep));

        SymbolImpact impact = work(analyse(pr));

        assertThat(impact.callers().items()).containsExactly(direct, dispatch, deep);
        assertThat(impact.callers().coverage()).isEqualTo(Coverage.COMPLETE);
        assertThat(impact.callers().items().get(1).via()).contains(SymbolId.of("a.Iface#call()"));
        assertThat(impact.directCallers()).isEqualTo(2);
        assertThat(impact.searched()).isEqualTo(pr.head);
    }

    @Test
    void entryPointsAndTestsAreSplit() {
        PrFixture pr = pr();
        EntryPath graphql = new EntryPath(
                entry("a.graphql.Api#get()", EntryPointKind.GRAPHQL_QUERY, "GraphQL query get"),
                List.of(site("a.graphql.Api#get()", RUN, API, 3, 2), site(RUN, WORK, PATH, 5, 1)));
        EntryPath test = new EntryPath(
                entry("a.SvcTest#works()", EntryPointKind.TEST, "Test SvcTest#works"),
                List.of(site("a.SvcTest#works()", WORK, "src/test/java/a/SvcTest.java", 7, 1)));
        pr.intel.paths(WORK_ID, List.of(graphql, test));

        SymbolImpact impact = work(analyse(pr));

        assertThat(impact.entryPoints().items()).containsExactly(graphql);
        assertThat(impact.entryPoints().coverage()).isEqualTo(Coverage.COMPLETE);
        assertThat(impact.tests().items()).containsExactly(test);
        assertThat(impact.tests().coverage()).isEqualTo(Coverage.COMPLETE);
        assertThat(impact.tested()).isTrue();
        assertThat(impact.knownUntested()).isFalse();
    }

    @Test
    void aCompleteSearchWithoutTestsIsKnownUntested() {
        SymbolImpact impact = work(analyse(pr()));

        assertThat(impact.tests().items()).isEmpty();
        assertThat(impact.knownUntested()).isTrue();
    }

    @Test
    void calleesAreListed() {
        PrFixture pr = pr();
        CallSite callee = site(WORK, "a.dao.Dao#save()", PATH, 9, 1);
        pr.intel.callees(WORK_ID, List.of(callee));

        SymbolImpact impact = work(analyse(pr));

        assertThat(impact.callees().items()).containsExactly(callee);
        assertThat(impact.callees().coverage()).isEqualTo(Coverage.COMPLETE);
    }

    @Test
    void graphDiffKeepsTheSymbolsOwnEdgesUnderBothIds() {
        PrFixture pr = new PrFixture(
                        Map.of(PATH, src("class Svc {", "    void work(int a) {", "        a();", "    }", "}")),
                        Map.of(PATH, src("class Svc {", "    void work(long a) {", "        b();", "    }", "}")))
                .ready()
                .modified(
                        SymbolKind.METHOD,
                        "Svc#work(int)",
                        "Svc#work(long)",
                        PATH,
                        "void work(int",
                        "void work(long",
                        ChangeKind.SIGNATURE,
                        ChangeKind.BODY);
        Edge toB = new Edge(SymbolId.of("Svc#work(long)"), SymbolId.of("Svc#b()"), ReferenceKind.CALL);
        Edge toA = new Edge(SymbolId.of("Svc#work(int)"), SymbolId.of("Svc#a()"), ReferenceKind.CALL);
        Edge elsewhere = new Edge(SymbolId.of("Other#x()"), SymbolId.of("Other#y()"), ReferenceKind.CALL);
        pr.intel.graphDiff(new GraphDiff(Set.of(toB, elsewhere), Set.of(toA)));

        SymbolImpact impact = analyse(pr).impacts().getFirst();

        assertThat(impact.added().items()).containsExactly(toB);
        assertThat(impact.removed().items()).containsExactly(toA);
        assertThat(impact.added().coverage()).isEqualTo(Coverage.COMPLETE);
    }

    @Test
    void overlayNotesAreReadAtTheSearchedSide() {
        PrFixture pr = pr();
        OverlayNote note = new OverlayNote(
                "service", "contract", Optional.of(WORK_ID), Optional.empty(), "works once per org", false);
        InMemoryOverlay overlay = new InMemoryOverlay(Optional.of(pr.base)).note(note);

        ImpactReport withOverlay = new ImpactAnalyser().analyse(pr.changes(), pr.facts, pr.intel, Optional.of(overlay));

        assertThat(work(withOverlay).overlay()).containsExactly(note);
        assertThat(work(analyse(pr)).overlay()).isEmpty();
    }

    @Test
    void aCrossCuttingChangeIsMarkedNotTraced() {
        PrFixture pr = pr();
        CrossCutting self = new CrossCutting(
                WORK_ID, CrossCutting.Kind.GRAPHQL_WRAPPER, 571, Set.of(EntryPointKind.GRAPHQL_FIELD), List.of(), "n");
        pr.intel.crossCutting(WORK_ID, self);

        SymbolImpact impact = work(analyse(pr));

        assertThat(impact.crossCutting()).isPresent();
        CrossCuttingReach reach = impact.crossCutting().get();
        assertThat(reach.self()).isTrue();
        assertThat(reach.marker()).isEqualTo(self);
        assertThat(reach.summary()).isEqualTo("affects every GraphQL field it wraps (571)");
        assertThat(impact.entryPoints().items()).isEmpty();
    }

    @Test
    void aSymbolUnderAWrapperHasTheChainDownFromIt() {
        PrFixture pr = pr();
        CallSite runToWork = site(RUN, WORK, PATH, 5, 1);
        CallSite syncToRun = site(SYNC.symbol().value(), RUN, API, 4, 2);
        pr.intel.callers(WORK_ID, List.of(runToWork, syncToRun));
        pr.intel.paths(
                WORK_ID, new PathResult(List.of(), false, Set.of(EntryPointKind.values()), false, Optional.of(SYNC)));

        CrossCuttingReach reach = work(analyse(pr)).crossCutting().orElseThrow();

        assertThat(reach.self()).isFalse();
        assertThat(reach.steps()).containsExactly(syncToRun, runToWork);
        assertThat(reach.summary())
                .isEqualTo("runs under a cross-cutting symbol: affects every GraphQL field it wraps (571)");
    }

    @Test
    void aBrokenChainUnderAWrapperIsEmpty() {
        assertThat(ImpactAnalyser.chain(
                        SYNC.symbol(), WORK_ID, List.of(site(SYNC.symbol().value(), RUN, API, 4, 2))))
                .isEmpty();
    }

    @Test
    void wrapperKindsAreSaidInWords() {
        CrossCutting filter = new CrossCutting(
                WORK_ID, CrossCutting.Kind.SERVLET_FILTER, 40, Set.of(EntryPointKind.REST), List.of(), "n");
        CrossCutting handler = new CrossCutting(
                WORK_ID, CrossCutting.Kind.ERROR_HANDLER, 40, Set.of(EntryPointKind.REST), List.of(), "n");
        CrossCutting other =
                new CrossCutting(WORK_ID, CrossCutting.Kind.OTHER, 3, Set.of(EntryPointKind.REST), List.of(), "n");

        assertThat(new CrossCuttingReach(filter, true, List.of()).summary())
                .isEqualTo("affects every matching request (40 entry points)");
        assertThat(new CrossCuttingReach(handler, true, List.of()).summary())
                .isEqualTo("affects the errors of every matching request (40 entry points)");
        assertThat(new CrossCuttingReach(other, true, List.of()).summary())
                .isEqualTo("affects every entry point it applies to (3)");
        assertThatThrownBy(() -> new CrossCuttingReach(filter, true, List.of(site(RUN, WORK, PATH, 1, 1))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSideNotIndexedAnswersNotReadyNeverEmpty() {
        PrFixture pr = pr();
        ChangeSet ready = pr.changes();
        InMemoryCodeFacts baseOnly = new InMemoryCodeFacts();
        baseOnly.at(pr.base);
        pr.intel.callers(SymbolId.of(GONE), List.of(site(RUN, GONE, PATH, 5, 1)));

        ImpactReport report = new ImpactAnalyser().analyse(ready, baseOnly, pr.intel, Optional.empty());

        assertThat(report.headIndex()).isEqualTo(IndexAvailability.NOT_INDEXED);
        SymbolImpact work = work(report);
        for (Answer<?> a : List.of(
                work.callers(), work.entryPoints(), work.callees(), work.tests(), work.added(), work.removed())) {
            assertThat(a.coverage()).isEqualTo(Coverage.INDEX_NOT_READY);
        }
        assertThat(work.knownUntested()).isFalse();
        SymbolImpact gone = report.of(SymbolId.of(GONE)).orElseThrow();
        assertThat(gone.searched()).isEqualTo(pr.base);
        assertThat(gone.callers().items()).hasSize(1);
        assertThat(gone.callers().coverage()).isEqualTo(Coverage.COMPLETE);
        assertThat(gone.added().coverage()).isEqualTo(Coverage.INDEX_NOT_READY);
    }

    @Test
    void symbolsUnknownGiveNoImpactsAndSaySo() {
        PrFixture unready = new PrFixture(Map.of(PATH, "a"), Map.of(PATH, "b"));
        unready.facts.at(unready.base);

        ImpactReport report =
                new ImpactAnalyser().analyse(unready.changes(), unready.facts, unready.intel, Optional.empty());

        assertThat(report.symbolsAvailable()).isFalse();
        assertThat(report.impacts()).isEmpty();
        assertThat(report.headIndex()).isEqualTo(IndexAvailability.NOT_INDEXED);
        assertThat(report.notes()).singleElement().asString().contains("changed symbols unknown");
    }

    @Test
    void truncatedSearchesAreCarriedAsSuch() {
        PrFixture pr = pr();
        pr.intel.callers(WORK_ID, new CallerResult(List.of(site(RUN, WORK, PATH, 5, 1)), true));
        pr.intel.paths(WORK_ID, new PathResult(List.of(), true));
        pr.intel.callees(WORK_ID, new CalleeResult(List.of(), true));
        pr.intel.graphDiff(new GraphDiff(Set.of(), Set.of(), true, Set.of()));

        SymbolImpact impact = work(analyse(pr));

        assertThat(impact.callers().coverage()).isEqualTo(Coverage.TRUNCATED);
        assertThat(impact.entryPoints().coverage()).isEqualTo(Coverage.TRUNCATED);
        assertThat(impact.tests().coverage()).isEqualTo(Coverage.TRUNCATED);
        assertThat(impact.callees().coverage()).isEqualTo(Coverage.TRUNCATED);
        assertThat(impact.added().coverage()).isEqualTo(Coverage.TRUNCATED);
        assertThat(impact.knownUntested()).isFalse();
    }

    @Test
    void anIndexWithoutTestEntryPointsLeavesTestsUnknown() {
        PrFixture pr = pr();
        pr.intel.paths(WORK_ID, new PathResult(List.of(), false, Set.of(EntryPointKind.MAIN), false));

        SymbolImpact impact = work(analyse(pr));

        assertThat(impact.tests().coverage()).isEqualTo(Coverage.NOT_RECORDED);
        assertThat(impact.entryPoints().coverage()).isEqualTo(Coverage.NOT_RECORDED);
        assertThat(impact.knownUntested()).isFalse();

        pr.intel.paths(WORK_ID, new PathResult(List.of(), false, Set.of(EntryPointKind.values()), true));
        assertThat(work(analyse(pr)).tests().coverage()).isEqualTo(Coverage.COMPLETE);
    }

    @Test
    void symbolsPastTheMostAreNotSearched() {
        PrFixture pr = pr();

        ImpactReport report = new ImpactAnalyser(1).analyse(pr.changes(), pr.facts, pr.intel, Optional.empty());

        assertThat(report.impacts().get(0).callers().coverage()).isEqualTo(Coverage.COMPLETE);
        SymbolImpact second = report.impacts().get(1);
        assertThat(second.callers().coverage()).isEqualTo(Coverage.NOT_SEARCHED);
        assertThat(second.tests().coverage()).isEqualTo(Coverage.NOT_SEARCHED);
        assertThat(report.notes()).anyMatch(n -> n.contains("first 1 of 2"));
        assertThat(new ImpactAnalyser().maxSymbols()).isEqualTo(ImpactAnalyser.MAX_SYMBOLS);
    }

    @Test
    void coverageWorstIsTheLessComplete() {
        assertThat(Coverage.COMPLETE.worst(Coverage.TRUNCATED)).isEqualTo(Coverage.TRUNCATED);
        assertThat(Coverage.TRUNCATED.worst(Coverage.COMPLETE)).isEqualTo(Coverage.TRUNCATED);
        assertThat(Coverage.TRUNCATED.worst(Coverage.INDEX_NOT_READY)).isEqualTo(Coverage.INDEX_NOT_READY);
        assertThat(Coverage.NOT_RECORDED.worst(Coverage.INDEX_NOT_READY)).isEqualTo(Coverage.NOT_RECORDED);
        assertThat(Coverage.NOT_SEARCHED.worst(Coverage.NOT_RECORDED)).isEqualTo(Coverage.NOT_SEARCHED);
        assertThatThrownBy(() -> new Answer<>(List.of(1), Coverage.INDEX_NOT_READY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pathsAreSearchedEightDeep() {
        PrFixture pr = pr();
        List<Integer> depths = new java.util.ArrayList<>();
        CodeIntel recording = new CodeIntel() {
            @Override
            public Optional<SymbolFact> definition(CommitSha c, RepoPath p, int line, int column) {
                return Optional.empty();
            }

            @Override
            public Optional<Hover> hover(CommitSha c, RepoPath p, int line, int column) {
                return Optional.empty();
            }

            @Override
            public ReferenceResult searchReferences(CommitSha c, SymbolId s) {
                return pr.intel.searchReferences(c, s);
            }

            @Override
            public CallerResult searchCallers(CommitSha c, SymbolId s, int depth) {
                depths.add(depth);
                return pr.intel.searchCallers(c, s, depth);
            }

            @Override
            public CalleeResult searchCallees(CommitSha c, SymbolId s) {
                return pr.intel.searchCallees(c, s);
            }

            @Override
            public OverrideResult searchOverrides(CommitSha c, SymbolId s) {
                return pr.intel.searchOverrides(c, s);
            }

            @Override
            public PathResult searchPaths(CommitSha c, SymbolId s, int maxDepth) {
                depths.add(maxDepth);
                return pr.intel.searchPaths(c, s, maxDepth);
            }

            @Override
            public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> s) {
                return pr.intel.graphDiff(base, head, s);
            }
        };

        new ImpactAnalyser().analyse(pr.changes(), pr.facts, recording, Optional.empty());

        assertThat(depths).isNotEmpty().allMatch(d -> d == 8);
    }

    @Test
    void aCrossCuttingMarkerOnTheCallersAloneStillCounts() {
        PrFixture pr = pr();
        CrossCutting self = new CrossCutting(
                WORK_ID, CrossCutting.Kind.SERVLET_FILTER, 12, Set.of(EntryPointKind.REST), List.of(), "n");
        pr.intel.callers(WORK_ID, new CallerResult(List.of(), false, Optional.of(self)));

        CrossCuttingReach reach = work(analyse(pr)).crossCutting().orElseThrow();

        assertThat(reach.self()).isTrue();
        assertThat(reach.marker()).isEqualTo(self);
    }

    @Test
    void aRemovedSymbolsOverlayNotesAreViewedAtTheMergeBase() {
        PrFixture pr = pr();
        SymbolId gone = SymbolId.of(GONE);
        OverlayNote note = new OverlayNote(
                "service", "contract", Optional.of(gone), Optional.of(RepoPath.of(PATH)), "used once", false);
        InMemoryOverlay overlay =
                new InMemoryOverlay(Optional.of(pr.base)).note(note).changed(pr.base, PATH);

        ImpactReport report = new ImpactAnalyser().analyse(pr.changes(), pr.facts, pr.intel, Optional.of(overlay));

        assertThat(report.of(gone).orElseThrow().overlay())
                .singleElement()
                .satisfies(n -> assertThat(n.stale()).isTrue());
    }
}
