package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Comparator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * "Expand" in the UI (DESIGN §6.4): the default path depth is 8, and a node at the cap is expanded by a further
 * {@code searchPaths} or {@code searchCallers} from it, which goes on past the cap.
 *
 * <pre>
 * d12 (main) ─► d11 ─► ... ─► d1 ─► d0
 * </pre>
 */
class ExpandTest {
    static final int CHAIN = 12;

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    static String d(int i) {
        return "x.Deep#d" + i + "()";
    }

    @BeforeEach
    void chain() {
        InMemoryCodeFacts.CommitFacts at =
                facts.at(C).type("x.Deep", "Deep.java", 1, 100).method(d(0), "Deep.java", 2, 2);
        for (int i = 1; i <= CHAIN; i++) {
            at.method(d(i), "Deep.java", 3 * i, 3 * i + 1).call(d(i), d(i - 1), "Deep.java", 3 * i + 1);
        }
        at.entryPoint(d(CHAIN), EntryPointKind.MAIN, "Main Deep");
    }

    @Test
    void expandingTheTopNodeAtTheCapContinuesPastIt() {
        int depth = GraphLimits.DEFAULT_PATH_DEPTH;
        PathResult capped = intel.searchPaths(C, s(d(0)), depth);
        assertThat(capped.paths()).as("the entry point is twelve calls up").isEmpty();

        // The node the user expands: the caller at the cap, the top of what the first search climbed
        CallerResult climbed = intel.searchCallers(C, s(d(0)), depth);
        SymbolId top = climbed.sites().stream()
                .max(Comparator.comparingInt(CallSite::depth))
                .orElseThrow()
                .caller();
        assertThat(top).isEqualTo(s(d(depth)));

        PathResult expanded = intel.searchPaths(C, top, depth);
        assertThat(expanded.paths())
                .singleElement()
                .satisfies(p -> assertThat(p.entryPoint().symbol()).isEqualTo(s(d(CHAIN))))
                .extracting(EntryPath::steps)
                .satisfies(steps -> assertThat(steps).hasSize(CHAIN - depth));
        assertThat(intel.searchCallers(C, top, depth).sites())
                .extracting(CallSite::caller)
                .containsExactly(s(d(depth + 1)), s(d(depth + 2)), s(d(depth + 3)), s(d(CHAIN)));
    }

    @Test
    void theDefaultPathDepthIsEight() {
        assertThat(GraphLimits.DEFAULT_PATH_DEPTH).isEqualTo(8);
        assertThat(intel.searchPaths(C, s(d(CHAIN - 8)), GraphLimits.DEFAULT_PATH_DEPTH)
                        .paths())
                .hasSize(1);
        assertThat(intel.searchPaths(C, s(d(CHAIN - 9)), GraphLimits.DEFAULT_PATH_DEPTH)
                        .paths())
                .isEmpty();
    }
}
