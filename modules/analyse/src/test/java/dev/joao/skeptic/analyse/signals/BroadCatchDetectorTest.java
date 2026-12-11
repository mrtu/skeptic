package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.BroadCatchDetector;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class BroadCatchDetectorTest {
    private static final String PATH = "src/a/Foo.java";

    private static String foo(String catchLine) {
        return src(
                "package a;",
                "class Foo {",
                "    void run() {",
                "        try {",
                "            work();",
                "        " + catchLine,
                "            log(e);",
                "        }",
                "    }",
                "}");
    }

    private static List<Signal> signals(String baseCatch, String headCatch) {
        Pr pr = Pr.of(Map.of(PATH, foo(baseCatch)), Map.of(PATH, foo(headCatch)));
        return pr.signals(new BroadCatchDetector());
    }

    @Test
    void anAddedCatchOfExceptionIsASignal() {
        List<Signal> signals = signals("} catch (IllegalStateException e) {", "} catch (Exception e) {");

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("broad-catch");
            assertThat(s.path()).contains(RepoPath.of(PATH));
            assertThat(s.line()).isEqualTo(OptionalInt.of(6));
            assertThat(s.message()).contains("\"Exception\"");
            assertThat(s.weight()).isEqualTo(SignalWeights.DEFAULTS.get("broad-catch"));
        });
    }

    @Test
    void throwableQualifiedFinalAndInAMultiCatchAreBroad() {
        assertThat(signals("} catch (IllegalStateException e) {", "} catch (final java.lang.Throwable e) {"))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("\"java.lang.Throwable\""));
        assertThat(signals("} catch (IllegalStateException e) {", "} catch (IOException | Exception e) {"))
                .hasSize(1);
    }

    @Test
    void aSpecificExceptionIsNotBroad() {
        assertThat(signals("} catch (IllegalStateException e) {", "} catch (IOException e) {"))
                .isEmpty();
        assertThat(signals("} catch (IllegalStateException e) {", "} catch (my.Exception e) {"))
                .isEmpty();
    }

    @Test
    void aBroadCatchTheDiffDidNotWriteIsNotASignal() {
        String base = src(
                "package a;",
                "class Foo {",
                "    void run() {",
                "        try {",
                "            work();",
                "        } catch (Exception e) {",
                "            log(e);",
                "        }",
                "    }",
                "}");
        String head = base.replace("work();", "work(1);");
        Pr pr = Pr.of(Map.of(PATH, base), Map.of(PATH, head));

        assertThat(pr.signals(new BroadCatchDetector())).isEmpty();
    }

    @Test
    void aCatchInACommentOrAStringIsNotCode() {
        assertThat(signals("} catch (IllegalStateException e) {", "} catch (IOException e) { // catch (Exception x)"))
                .isEmpty();
        String base = src("package a;", "class Foo {", "    String s = \"\";", "}");
        String head = src(
                "package a;",
                "class Foo {",
                "    String s = \"try { } catch (Exception e) { }\";",
                "    /* catch (Throwable t) { } */",
                "}");
        Pr pr = Pr.of(Map.of(PATH, base), Map.of(PATH, head));

        assertThat(pr.signals(new BroadCatchDetector())).isEmpty();
    }

    @Test
    void theSymbolIsTheChangedMethodWhenBothSidesAreIndexed() {
        Pr pr = Pr.of(
                Map.of(PATH, foo("} catch (IllegalStateException e) {")), Map.of(PATH, foo("} catch (Exception e) {")));
        for (var side : List.of(pr.base(), pr.head())) {
            side.symbol(Pr.type("a.Foo", PATH, 2, 10)).symbol(Pr.method("a.Foo#run()", PATH, 3, 9, "void run()"));
        }

        assertThat(pr.signals(new BroadCatchDetector()))
                .singleElement()
                .satisfies(s -> assertThat(s.symbol()).isEqualTo(Optional.of(SymbolId.of("a.Foo#run()"))));
    }

    @Test
    void itRunsWithNoIndex() {
        Pr pr = Pr.of(
                Map.of(PATH, foo("} catch (IllegalStateException e) {")), Map.of(PATH, foo("} catch (Exception e) {")));

        SignalReport report = pr.run(new BroadCatchDetector());

        assertThat(report.outcome("broad-catch").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.COMPLETE);
        assertThat(report.signals())
                .singleElement()
                .satisfies(s -> assertThat(s.symbol()).isEmpty());
    }
}
