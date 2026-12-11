package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.EmptyCatchDetector;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class EmptyCatchDetectorTest {
    private static final String PATH = "src/a/Foo.java";

    private static List<Signal> signals(String base, String head) {
        return Pr.of(Map.of(PATH, base), Map.of(PATH, head)).signals(new EmptyCatchDetector());
    }

    private static String body(String... lines) {
        String[] all = new String[lines.length + 4];
        all[0] = "package a;";
        all[1] = "class Foo {";
        System.arraycopy(lines, 0, all, 2, lines.length);
        all[lines.length + 2] = "    void other() { }";
        all[lines.length + 3] = "}";
        return src(all);
    }

    @Test
    void anAddedEmptyCatchIsASignal() {
        String base = body("    void run() {", "        work();", "    }");
        String head = body(
                "    void run() {",
                "        try {",
                "            work();",
                "        } catch (IOException e) {",
                "        }",
                "    }");

        assertThat(signals(base, head)).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("empty-catch");
            assertThat(s.line()).isEqualTo(OptionalInt.of(6));
            assertThat(s.message()).contains("\"IOException\"").doesNotContain("comment");
        });
    }

    @Test
    void aCatchEmptiedByARemovalIsASignal() {
        String base = body(
                "    void run() {",
                "        try {",
                "            work();",
                "        } catch (IOException e) {",
                "            log(e);",
                "        }",
                "    }");
        String head = body(
                "    void run() {",
                "        try {",
                "            work();",
                "        } catch (IOException e) {",
                "        }",
                "    }");

        assertThat(signals(base, head))
                .singleElement()
                .satisfies(s -> assertThat(s.line()).isEqualTo(OptionalInt.of(6)));
    }

    @Test
    void aCommentAloneCountsAsEmptyAndIsSaid() {
        String base = body("    void run() {", "        work();", "    }");
        String head = body("    void run() {", "        try { work(); } catch (IOException e) { /* fine */ }", "    }");

        assertThat(signals(base, head))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("a comment only"));
    }

    @Test
    void aCatchWithCodeIsNotEmpty() {
        String base = body("    void run() {", "        work();", "    }");
        String head = body(
                "    void run() {",
                "        try {",
                "            work();",
                "        } catch (IOException e) {",
                "            throw new IllegalStateException(e);",
                "        }",
                "    }");

        assertThat(signals(base, head)).isEmpty();
    }

    @Test
    void anEmptyCatchTheDiffDidNotTouchIsNotASignal() {
        String base = body(
                "    void run() {",
                "        try {",
                "            work();",
                "        } catch (IOException e) {",
                "        }",
                "    }",
                "",
                "",
                "",
                "",
                "    int x = 1;");
        String head = base.replace("int x = 1;", "int x = 2;");

        assertThat(signals(base, head)).isEmpty();
    }
}
