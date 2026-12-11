package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.UntestedChangeDetector;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;

class UntestedChangeDetectorTest {
    private static final String PATH = "src/a/Util.java";
    private static final SymbolId FORMAT = SymbolId.of("a.Util#format()");

    private static Pr pr(String path, Set<String> modifiers) {
        Pr pr = Pr.of(
                Map.of(
                        path,
                        src(
                                "package a;",
                                "class Util {",
                                "    String format() {",
                                "        return \"a\";",
                                "    }",
                                "}")),
                Map.of(
                        path,
                        src(
                                "package a;",
                                "class Util {",
                                "    String format() {",
                                "        return \"b\";",
                                "    }",
                                "}")));
        for (var side : List.of(pr.base(), pr.head())) {
            side.symbol(Pr.type("a.Util", path, 2, 6))
                    .symbol(Pr.symbol(
                            SymbolKind.METHOD,
                            FORMAT.value(),
                            path,
                            3,
                            5,
                            Optional.of("a.Util"),
                            "String format()",
                            modifiers,
                            List.of()));
        }
        return pr;
    }

    private static EntryPath path(EntryPointKind kind, String symbol) {
        return new EntryPath(
                new EntryPointFact(SymbolId.of(symbol), kind, kind + " " + symbol, false, Map.of()), List.of());
    }

    @Test
    void aChangedMethodNoTestReachesIsASignal() {
        Pr pr = pr(PATH, Set.of("public"));
        pr.intel.paths(FORMAT, List.of(path(EntryPointKind.REST, "a.Api#get()")));

        assertThat(pr.signals(new UntestedChangeDetector())).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("untested-change");
            assertThat(s.symbol()).contains(FORMAT);
            assertThat(s.line()).isEqualTo(OptionalInt.of(3));
            assertThat(s.message()).contains("\"Util#format\"");
        });
    }

    @Test
    void aMethodATestReachesIsNotASignal() {
        Pr pr = pr(PATH, Set.of("public"));
        pr.intel.paths(
                FORMAT,
                List.of(path(EntryPointKind.REST, "a.Api#get()"), path(EntryPointKind.TEST, "a.UtilTest#formats()")));

        assertThat(pr.signals(new UntestedChangeDetector())).isEmpty();
    }

    @Test
    void aSearchCutAtALimitIsANoteNotASignal() {
        Pr pr = pr(PATH, Set.of("public"));
        pr.intel.paths(FORMAT, new PathResult(List.of(), true));

        SignalReport report = pr.run(new UntestedChangeDetector());

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("untested-change").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.PARTIAL);
    }

    @Test
    void anIndexWithNoTestEntryPointsJudgesNothing() {
        Pr pr = pr(PATH, Set.of("public"));
        pr.intel.paths(FORMAT, new PathResult(List.of(), false, Set.of(EntryPointKind.MAIN), false));

        SignalReport report = pr.run(new UntestedChangeDetector());

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("untested-change").orElseThrow().notes())
                .anySatisfy(n -> assertThat(n).contains("no test entry points"));
    }

    @Test
    void testCodeAndAbstractMethodsAreLeftOut() {
        Pr test = pr("src/test/a/Util.java", Set.of("public"));
        Pr abstractMethod = pr(PATH, Set.of("public", "abstract"));

        assertThat(test.signals(new UntestedChangeDetector())).isEmpty();
        assertThat(abstractMethod.signals(new UntestedChangeDetector())).isEmpty();
    }

    @Test
    void withoutTheHeadIndexItIsSkipped() {
        Pr pr = Pr.of(Map.of(PATH, "class A {}\n"), Map.of(PATH, "class A { }\n"));

        assertThat(pr.run(new UntestedChangeDetector())
                        .outcome("untested-change")
                        .orElseThrow()
                        .status())
                .isEqualTo(DetectorOutcome.Status.SKIPPED);
    }
}
