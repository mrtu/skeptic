package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.TestDisabledDetector;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class TestDisabledDetectorTest {
    private static final String PATH = "src/test/a/FooTest.java";

    private static List<Signal> signals(String base, String head) {
        return Pr.of(Map.of(PATH, base), Map.of(PATH, head)).signals(new TestDisabledDetector());
    }

    private static String test(String... annotations) {
        String[] lines = new String[annotations.length + 6];
        lines[0] = "package a;";
        lines[1] = "class FooTest {";
        System.arraycopy(annotations, 0, lines, 2, annotations.length);
        lines[annotations.length + 2] = "    @Test";
        lines[annotations.length + 3] = "    void works() {";
        lines[annotations.length + 4] = "    }";
        lines[annotations.length + 5] = "}";
        return src(lines);
    }

    @Test
    void anAddedDisabledIsASignal() {
        assertThat(signals(test(), test("    @Disabled(\"flaky\")")))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.kind()).isEqualTo("test-disabled");
                    assertThat(s.line()).isEqualTo(OptionalInt.of(3));
                    assertThat(s.message()).contains("\"@Disabled\"");
                });
    }

    @Test
    void anAddedQualifiedIgnoreIsASignal() {
        assertThat(signals(test(), test("    @org.junit.Ignore")))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("\"@org.junit.Ignore\""));
    }

    @Test
    void otherAnnotationsCommentsAndStringsAreNot() {
        assertThat(signals(test(), test("    @DisabledOnOs(OS.WINDOWS)"))).isEmpty();
        assertThat(signals(test(), test("    // @Disabled until the fix"))).isEmpty();
        assertThat(signals(test(), test("    String reason = \"@Ignore\";"))).isEmpty();
    }

    @Test
    void aDisabledMovedWithinTheFileIsNotAdded() {
        String base = test("    @Disabled(\"flaky\")", "    int a;");
        String head = test("    int a;", "    @Disabled(\"flaky\")");

        assertThat(signals(base, head)).isEmpty();
    }

    @Test
    void aDisabledAlreadyThereIsNotASignal() {
        String base = test("    @Disabled(\"flaky\")", "    int a;");
        String head = test("    @Disabled(\"flaky\")", "    int b;");

        assertThat(signals(base, head)).isEmpty();
    }
}
