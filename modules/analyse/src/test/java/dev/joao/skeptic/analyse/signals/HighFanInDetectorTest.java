package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.HighFanInDetector;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class HighFanInDetectorTest {
    private static final String PATH = "src/a/Util.java";
    private static final SymbolId FORMAT = SymbolId.of("a.Util#format()");

    private static Pr pr() {
        Pr pr = Pr.of(
                Map.of(
                        PATH,
                        src(
                                "package a;",
                                "class Util {",
                                "    String format() {",
                                "        return \"a\";",
                                "    }",
                                "}")),
                Map.of(
                        PATH,
                        src(
                                "package a;",
                                "class Util {",
                                "    String format() {",
                                "        return \"b\";",
                                "    }",
                                "}")));
        for (var side : List.of(pr.base(), pr.head())) {
            side.symbol(Pr.type("a.Util", PATH, 2, 6)).symbol(Pr.method(FORMAT.value(), PATH, 3, 5, "String format()"));
        }
        return pr;
    }

    /** {@code sites} call sites spread over {@code callers} calling methods. */
    private static List<CallSite> sites(int callers, int sites) {
        List<CallSite> out = new ArrayList<>();
        for (int i = 0; i < sites; i++) {
            out.add(new CallSite(
                    SymbolId.of("b.Caller" + (i % callers) + "#m()"),
                    FORMAT,
                    RepoPath.of("src/b/Caller.java"),
                    i + 1,
                    ReferenceKind.CALL,
                    Confidence.RESOLVED,
                    Optional.empty(),
                    1));
        }
        return out;
    }

    @Test
    void moreCallersThanTheThresholdIsASignal() {
        Pr pr = pr();
        pr.intel.callers(FORMAT, sites(21, 21));

        assertThat(pr.signals(new HighFanInDetector())).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("high-fan-in");
            assertThat(s.symbol()).contains(FORMAT);
            assertThat(s.line()).isEqualTo(OptionalInt.of(3));
            assertThat(s.message()).contains("\"Util#format\" has 21 direct callers");
        });
    }

    @Test
    void aCutSearchSaysAtLeast() {
        Pr pr = pr();
        pr.intel.callers(FORMAT, new CallerResult(sites(30, 30), true));

        assertThat(pr.signals(new HighFanInDetector()))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("at least 30"));
    }

    @Test
    void theThresholdItselfIsNotHigh() {
        Pr pr = pr();
        pr.intel.callers(FORMAT, sites(20, 20));

        assertThat(pr.signals(new HighFanInDetector())).isEmpty();
    }

    @Test
    void manyCallSitesFromFewMethodsAreFewCallers() {
        Pr pr = pr();
        pr.intel.callers(FORMAT, sites(5, 40));

        assertThat(pr.signals(new HighFanInDetector())).isEmpty();
    }

    @Test
    void theThresholdComesFromTheRules() {
        Pr pr = pr();
        pr.intel.callers(FORMAT, sites(5, 5));
        SignalRules rules = SignalRules.parse(RulesJson.withHighFanIn(4));

        assertThat(pr.run(new HighFanInDetector(), rules).signals()).hasSize(1);
    }

    @Test
    void withoutTheHeadIndexItIsSkipped() {
        Pr pr = Pr.of(Map.of(PATH, "class A {}\n"), Map.of(PATH, "class A { }\n"));
        pr.intel.callers(FORMAT, sites(30, 30));

        SignalReport report = pr.run(new HighFanInDetector());

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("high-fan-in").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.SKIPPED);
    }
}
