package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.TestDeletedWithCodeDetector;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TestDeletedWithCodeDetectorTest {
    private static final String UTIL = "src/a/Util.java";
    private static final String TEST = "src/test/a/UtilTest.java";
    private static final String FORMAT = "a.Util#format()";

    private static String util(String value) {
        return src(
                "package a;",
                "class Util {",
                "    String format() {",
                "        return \"" + value + "\";",
                "    }",
                "}");
    }

    private static final String TEST_BASE = src(
            "package a;",
            "class UtilTest {",
            "    @Test",
            "    void formats() {",
            "        new Util().format();",
            "    }",
            "    @Test",
            "    void other() {",
            "        run();",
            "    }",
            "}");
    private static final String TEST_HEAD =
            src("package a;", "class UtilTest {", "    @Test", "    void other() {", "        run();", "    }", "}");

    /** A PR removing {@code UtilTest#formats}, with {@code Util} at the head as given. */
    private static Pr pr(String headValue, String... formatsAnnotations) {
        Pr pr = Pr.of(Map.of(UTIL, util("a"), TEST, TEST_BASE), Map.of(UTIL, util(headValue), TEST, TEST_HEAD));
        pr.base()
                .symbol(Pr.type("a.Util", UTIL, 2, 6))
                .symbol(Pr.method(FORMAT, UTIL, 3, 5, "String format()"))
                .symbol(Pr.type("a.UtilTest", TEST, 2, 11))
                .symbol(Pr.method("a.UtilTest#formats()", TEST, 3, 6, "void formats()", formatsAnnotations))
                .symbol(Pr.method("a.UtilTest#other()", TEST, 7, 10, "void other()", "Test"))
                .call("a.UtilTest#formats()", FORMAT, TEST, 5);
        pr.head()
                .symbol(Pr.type("a.Util", UTIL, 2, 6))
                .symbol(Pr.method(FORMAT, UTIL, 3, 5, "String format()"))
                .symbol(Pr.type("a.UtilTest", TEST, 2, 7))
                .symbol(Pr.method("a.UtilTest#other()", TEST, 3, 6, "void other()", "Test"));
        return pr;
    }

    @Test
    void aTestRemovedWithTheCodeItCalledChangedIsASignal() {
        assertThat(pr("b", "org.junit.jupiter.api.Test").signals(new TestDeletedWithCodeDetector()))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.kind()).isEqualTo("test-deleted-with-code");
                    assertThat(s.symbol()).contains(SymbolId.of("a.UtilTest#formats()"));
                    assertThat(s.path()).contains(RepoPath.of(TEST));
                    assertThat(s.line()).isEmpty();
                    assertThat(s.message()).contains("\"UtilTest#formats\"").contains("\"Util#format\" (changed)");
                });
    }

    @Test
    void aTestRemovedWhileItsCodeStaysIsNotASignal() {
        assertThat(pr("a", "Test").signals(new TestDeletedWithCodeDetector())).isEmpty();
    }

    @Test
    void aRemovedMethodThatIsNotATestIsNotASignal() {
        assertThat(pr("b").signals(new TestDeletedWithCodeDetector())).isEmpty();
    }

    @Test
    void withoutTheMergeBaseIndexItIsSkipped() {
        Pr pr = Pr.of(Map.of(UTIL, util("a"), TEST, TEST_BASE), Map.of(UTIL, util("b"), TEST, TEST_HEAD));
        pr.head().symbol(Pr.type("a.Util", UTIL, 2, 6));

        DetectorOutcome outcome = pr.run(new TestDeletedWithCodeDetector())
                .outcome("test-deleted-with-code")
                .orElseThrow();

        assertThat(outcome.status()).isEqualTo(DetectorOutcome.Status.SKIPPED);
        assertThat(outcome.notes()).singleElement().asString().contains("merge-base is not indexed");
    }
}
