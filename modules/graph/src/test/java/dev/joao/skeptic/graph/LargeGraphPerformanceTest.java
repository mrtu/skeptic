package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * The graph's queries on a synthetic commit of netspring's order of size (GRF-2): 10,000 methods in ten layers of
 * 1,000, 50,000 call edges, 400 interface methods with four implementations each, cycles within and across layers, 500
 * entry points, and two wrappers wrapping 400 GraphQL fetchers. Reads go through {@link CountingCodeFacts} and are
 * bounded, and the time limits are generous so a loaded machine never fails them while quadratic work still would.
 * The measured times are printed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LargeGraphPerformanceTest {
    static final int LAYERS = 10;
    static final int WIDTH = 1_000;
    static final int CALL_EDGES = 50_000;
    static final int FETCHERS = 400;
    static final int INTERFACES = 400;
    static final String HOT = "p.Util#hot()";
    static final String SYNC = "p.Fetchers#sync(p.Fetcher)";
    static final String ASYNC = "p.Fetchers#async(p.Fetcher)";
    static final String WIRE = "p.Wiring#wire()";
    static final String INIT = "p.Wiring#init()";

    /** Edges of the base commit left out of the head, one in this many: 1%. */
    static final int CHANGED_EVERY = 100;

    static final Duration SEARCH_LIMIT = Duration.ofSeconds(3);
    static final Duration DIFF_LIMIT = Duration.ofSeconds(10);
    static final Duration EXPORT_LIMIT = Duration.ofSeconds(20);

    LargeGraphFacts facts = new LargeGraphFacts();
    CountingCodeFacts counted = new CountingCodeFacts(facts);
    int changed;

    static String m(int layer, int i) {
        return "p.L" + layer + ".C" + i / 50 + "#m" + i + "()";
    }

    static String path(int layer, int i) {
        return "p/L" + layer + "/C" + i / 50 + ".java";
    }

    static int line(int i) {
        return i % 50 * 3 + 1;
    }

    @BeforeAll
    void build() {
        changed = 0;
        build(D, false);
        build(C, true);
        assertThat(facts.at(D).callEdges()).isEqualTo(CALL_EDGES);
    }

    /**
     * The same graph for both commits, from one seed. The head replaces 1% of the edges between layer methods with
     * calls to new methods, so the wiring and the wrappers stay as they are.
     */
    private void build(CommitSha commit, boolean head) {
        LargeGraphFacts.Commit at = facts.at(commit);
        Random random = new Random(42);
        int[] edges = {0};
        Edge edge = (from, to, path, line) -> {
            edges[0]++;
            if (head && edges[0] % CHANGED_EVERY == 0 && from.startsWith("p.L")) {
                changed++;
                at.reference(from, "p.New#n" + edges[0] + "()", ReferenceKind.CALL, path, line);
            } else {
                at.reference(from, to, ReferenceKind.CALL, path, line);
            }
        };
        for (int l = 0; l < LAYERS; l++) {
            for (int i = 0; i < WIDTH; i++) {
                at.method(m(l, i), path(l, i), line(i));
            }
        }
        at.method(HOT, "p/Util.java", 1).method("p.Util#log()", "p/Util.java", 5);
        // Four callers per method from the layer above
        for (int l = 1; l < LAYERS; l++) {
            for (int i = 0; i < WIDTH; i++) {
                for (int k = 0; k < 4; k++) {
                    int caller = random.nextInt(WIDTH);
                    edge.add(m(l - 1, caller), m(l, i), path(l - 1, caller), line(caller) + 1);
                }
            }
        }
        // A hot utility called from 2,000 methods
        for (int k = 0; k < 2_000; k++) {
            int l = 1 + random.nextInt(LAYERS - 1);
            int caller = random.nextInt(WIDTH);
            edge.add(m(l, caller), HOT, path(l, caller), line(caller) + 2);
        }
        // Cycles: rings within each layer, and calls back up two layers
        for (int l = 0; l < LAYERS; l++) {
            for (int i = 0; i < WIDTH; i += 5) {
                edge.add(m(l, i), m(l, (i + 1) % WIDTH), path(l, i), line(i) + 1);
            }
            for (int i = 0; l >= 2 && i < WIDTH; i += 10) {
                edge.add(m(l, i), m(l - 2, i), path(l, i), line(i) + 2);
            }
        }
        // Dispatch: interface methods implemented four times each, called twice from the layer above
        for (int j = 0; j < INTERFACES; j++) {
            String iface = "p.I" + j + "#m()";
            int layer = 2 + j % (LAYERS - 2);
            at.symbol(SymbolKind.METHOD, iface, "p/I" + j + ".java", 1);
            for (int k = 0; k < 4; k++) {
                at.override(m(layer, (j * 7 + k * 250) % WIDTH), iface);
            }
            for (int k = 0; k < 2; k++) {
                int caller = random.nextInt(WIDTH);
                edge.add(m(layer - 1, caller), iface, path(layer - 1, caller), line(caller) + 2);
            }
        }
        // Two wrappers, each with a lambda calling a helper, registered by a wiring method with 400 fetchers
        at.symbol(SymbolKind.CLASS, "p.Fetchers", "p/Fetchers.java", 1)
                .method(SYNC, "p/Fetchers.java", 2)
                .symbol(SymbolKind.LAMBDA, SYNC + "$lambda1", "p/Fetchers.java", 3)
                .method(ASYNC, "p/Fetchers.java", 6)
                .symbol(SymbolKind.LAMBDA, ASYNC + "$lambda1", "p/Fetchers.java", 7)
                .reference(SYNC, SYNC + "$lambda1", ReferenceKind.CONTAINS_LAMBDA, "p/Fetchers.java", 3)
                .reference(ASYNC, ASYNC + "$lambda1", ReferenceKind.CONTAINS_LAMBDA, "p/Fetchers.java", 7)
                .method(WIRE, "p/Wiring.java", 2)
                .method(INIT, "p/Wiring.java", 900);
        edge.add(SYNC + "$lambda1", "p.Util#log()", "p/Fetchers.java", 4);
        edge.add(ASYNC + "$lambda1", "p.Util#log()", "p/Fetchers.java", 8);
        edge.add(INIT, WIRE, "p/Wiring.java", 901);
        edge.add(WIRE, SYNC, "p/Wiring.java", 3);
        edge.add(WIRE, ASYNC, "p/Wiring.java", 4);
        for (int i = 0; i < FETCHERS; i++) {
            at.reference(WIRE, m(0, i), ReferenceKind.METHOD_REF, "p/Wiring.java", 5 + i);
            edges[0]++;
            String wrapper = i < 300 ? SYNC : ASYNC;
            EntryPointKind kind = i < 200
                    ? EntryPointKind.GRAPHQL_QUERY
                    : i < 300 ? EntryPointKind.GRAPHQL_MUTATION : EntryPointKind.GRAPHQL_FIELD;
            at.entryPoint(new EntryPointFact(
                    s(m(0, i)),
                    kind,
                    "GraphQL field f" + i,
                    false,
                    Map.of(
                            "type",
                            "T",
                            "field",
                            "f" + i,
                            "wrapper",
                            wrapper,
                            "at",
                            "p/Wiring.java:" + (wrapper.equals(SYNC) ? 3 : 4))));
        }
        // The other 100 entry points: REST, main, background, a filter and the lifecycle method
        for (int i = FETCHERS; i < FETCHERS + 80; i++) {
            at.entryPoint(new EntryPointFact(s(m(0, i)), EntryPointKind.REST, "GET /r" + i, false, Map.of()));
        }
        for (int i = FETCHERS + 80; i < FETCHERS + 96; i++) {
            at.entryPoint(new EntryPointFact(s(m(0, i)), EntryPointKind.MAIN, "Main " + i, false, Map.of()));
        }
        for (int i = FETCHERS + 96; i < FETCHERS + 98; i++) {
            at.entryPoint(
                    new EntryPointFact(s(m(0, i)), EntryPointKind.BACKGROUND, "Background " + i, false, Map.of()));
        }
        at.entryPoint(
                new EntryPointFact(s(m(0, FETCHERS + 98)), EntryPointKind.SERVLET_FILTER, "Filter F", true, Map.of()));
        at.entryPoint(new EntryPointFact(s(INIT), EntryPointKind.LIFECYCLE, "Lifecycle init", false, Map.of()));
        // Fill up to the call edge count with calls one to three layers down
        while (edges[0] < CALL_EDGES) {
            int l = random.nextInt(LAYERS - 1);
            int down = Math.min(LAYERS - 1, l + 1 + random.nextInt(3));
            int caller = random.nextInt(WIDTH);
            edge.add(m(l, caller), m(down, random.nextInt(WIDTH)), path(l, caller), line(caller) + 2);
        }
    }

    @FunctionalInterface
    interface Edge {
        void add(String from, String to, String path, int line);
    }

    private static <T> Timed<T> timed(String what, Supplier<T> query) {
        long start = System.nanoTime();
        T value = query.get();
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        System.out.println("Performance: " + what + " in " + took.toMillis() + " ms");
        return new Timed<>(value, took);
    }

    record Timed<T>(T value, Duration took) {}

    @Test
    void aPathSearchAtDepthEightFromADeepSymbolIsBounded() {
        GraphCodeIntel intel = new GraphCodeIntel(counted);
        counted.reset();

        Timed<PathResult> found =
                timed("path search at depth 8 from layer 8", () -> intel.searchPaths(C, s(m(8, 123)), 8));

        System.out.println("GRF-2 performance: path search read " + counted.reads() + " times, "
                + found.value().paths().size() + " paths");
        assertThat(found.value().paths()).isNotEmpty();
        assertThat(found.value().truncated()).isFalse();
        assertThat(found.took()).isLessThan(SEARCH_LIMIT);
        // Each symbol climbed costs a few lookups (its calls, its overridden methods, its containers), never a scan
        assertThat(counted.reads()).isLessThan(8 * LAYERS * WIDTH);
        assertThat(counted.calls("references") + counted.calls("referencesOfKinds") + counted.calls("symbols"))
                .isZero();
    }

    @Test
    void aCallersSearchOfAHotSymbolStopsAtTheResultLimit() {
        GraphCodeIntel intel = new GraphCodeIntel(counted);
        counted.reset();

        Timed<CallerResult> found =
                timed("callers of a symbol with 2,000 callers", () -> intel.searchCallers(C, s(HOT), 3));

        System.out.println("GRF-2 performance: callers search read " + counted.reads() + " times");
        assertThat(found.value().sites()).hasSize(GraphLimits.DEFAULT.maxResults());
        assertThat(found.value().truncated()).isTrue();
        assertThat(found.took()).isLessThan(SEARCH_LIMIT);
        assertThat(counted.reads()).isLessThan(1_000);
    }

    @Test
    void aWholeCommitDiffOfTwoLargeCommitsIsBounded() {
        GraphCodeIntel intel = new GraphCodeIntel(counted);
        counted.reset();

        Timed<GraphDiff> diff = timed(
                "whole-commit diff of two commits differing by 1% of edges",
                () -> intel.graphDiff(D, C, Optional.empty()));

        System.out.println("GRF-2 performance: diff of " + diff.value().added().size() + " added and "
                + diff.value().removed().size() + " removed edges, " + counted.reads() + " reads");
        assertThat(diff.value().complete()).isTrue();
        assertThat(diff.value().added()).hasSize(changed);
        assertThat(diff.value().removed()).isNotEmpty().hasSizeLessThanOrEqualTo(changed);
        assertThat(diff.took()).isLessThan(DIFF_LIMIT);
        assertThat(counted.calls("referencesOfKinds")).isEqualTo(2);
        assertThat(counted.calls("referencesTo") + counted.calls("referencesFrom"))
                .isZero();
    }

    @Test
    void theWrappersCountTheirFetchersAndAHelperInsideOneStopsThere() {
        GraphCodeIntel intel = new GraphCodeIntel(counted);

        Timed<PathResult> sync = timed("path search of a wrapper", () -> intel.searchPaths(C, s(SYNC), 8));
        Timed<PathResult> log =
                timed("path search of a helper inside both wrappers", () -> intel.searchPaths(C, s("p.Util#log()"), 8));

        assertThat(sync.value().crossCutting()).map(CrossCutting::wraps).contains(300);
        assertThat(intel.searchPaths(C, s(ASYNC), 8).crossCutting())
                .map(CrossCutting::wraps)
                .contains(100);
        assertThat(sync.value().paths()).isEmpty();
        assertThat(log.value().paths()).isEmpty();
        assertThat(log.value().crossCutting()).isPresent();
        assertThat(sync.took()).isLessThan(SEARCH_LIMIT);
        assertThat(log.took()).isLessThan(SEARCH_LIMIT);
    }

    /**
     * GRF-3: the whole commit exported, its 50,000 call edges and their dispatch expansions, written as JSON and read
     * back, and its id map, under a generous bound. The export reads each file's references once and never scans them.
     */
    @Test
    void aWholeCommitExportOfFiftyThousandEdgesIsQuickAndValid() {
        counted.reset();
        Timed<GraphDocument> graph = timed(
                "graph export of the whole commit",
                () -> GraphExport.graph(counted, C, ExportScope.WHOLE, Instant.EPOCH, "Skeptic test"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Timed<Integer> written = timed("graph export written as JSON", () -> {
            GraphExport.write(graph.value(), out);
            return out.size();
        });
        Timed<GraphDocument> read = timed(
                "graph export read back", () -> GraphExport.readGraph(new ByteArrayInputStream(out.toByteArray())));
        Timed<IdsDocument> ids =
                timed("id map of the whole commit", () -> GraphExport.ids(facts, C, ExportScope.WHOLE, Instant.EPOCH));

        GraphDocument doc = graph.value();
        long direct = doc.edges().stream()
                .filter(e -> e.resolution() != GraphDocument.Resolution.DISPATCH)
                .count();
        long dispatch = doc.edges().size() - direct;
        long wrapped = doc.edges().stream()
                .filter(e -> e.via()
                        .filter(v -> v.value().equals(SYNC) || v.value().equals(ASYNC))
                        .isPresent())
                .count();
        System.out.println("GRF-3 performance: " + doc.symbols().size() + " symbols, " + direct + " edges, "
                + dispatch + " dispatch edges, " + doc.entryPoints().size() + " entry points, "
                + written.value() / 1024 + " KiB, " + counted.reads() + " reads");
        assertThat(direct).isEqualTo(facts.at(C).references());
        assertThat(facts.at(C).callEdges()).isGreaterThanOrEqualTo(CALL_EDGES);
        // Each call of an interface method is expanded to its four implementations (the head replaced a few calls)
        long interfaceCalls = doc.edges().stream()
                .filter(e -> e.resolution() == GraphDocument.Resolution.RESOLVED
                        && e.to().value().startsWith("p.I"))
                .count();
        assertThat(interfaceCalls).isBetween((long) INTERFACES, (long) INTERFACES * 2);
        assertThat(dispatch).isEqualTo(interfaceCalls * 4);
        assertThat(doc.edges())
                .filteredOn(e -> e.resolution() == GraphDocument.Resolution.DISPATCH)
                .allMatch(e -> e.via().filter(v -> v.value().startsWith("p.I")).isPresent());
        assertThat(wrapped).isEqualTo(FETCHERS);
        assertThat(doc.entryPoints()).hasSize(500);
        assertThat(read.value()).isEqualTo(doc);
        assertThat(ids.value().entries()).isNotEmpty();
        assertThat(graph.took().plus(written.took())).isLessThan(EXPORT_LIMIT);
        assertThat(ids.took()).isLessThan(EXPORT_LIMIT);
        assertThat(counted.calls("references") + counted.calls("referencesOfKinds") + counted.calls("referencesTo"))
                .isZero();
    }
}
