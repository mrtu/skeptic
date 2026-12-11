package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.NewConfigKeyDetector;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class NewConfigKeyDetectorTest {
    private static List<Signal> signals(String path, String base, String head) {
        return Pr.of(Map.of(path, base), Map.of(path, head)).signals(new NewConfigKeyDetector());
    }

    @Test
    void aNewPropertiesKeyIsASignal() {
        assertThat(signals("conf/app.properties", "a.b=1\n", "a.b=1\n# note\nc.d = 2\n"))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.kind()).isEqualTo("new-config-key");
                    assertThat(s.line()).isEqualTo(OptionalInt.of(3));
                    assertThat(s.message()).contains("\"c.d\"");
                });
    }

    @Test
    void aNewNestedYamlKeyIsNamedByItsPath() {
        String base = src("server:", "  port: 80", "  host: x");
        String head = src("server:", "  port: 80", "  timeout:", "    read: 5", "  host: x");

        assertThat(signals("conf/app.yml", base, head))
                .extracting(Signal::message, s -> s.line().orElseThrow())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "new config key \"server.timeout\": check its default, that every environment sets it"
                                        + " if it must, and its docs",
                                3),
                        org.assertj.core.groups.Tuple.tuple(
                                "new config key \"server.timeout.read\": check its default, that every environment sets"
                                        + " it if it must, and its docs",
                                4));
    }

    @Test
    void aHoconKeyInABlockIsNamedByItsPath() {
        String base = src("db {", "  url = \"x\"", "}");
        String head = src("db {", "  url = \"x\"", "  pool = 4", "}");

        assertThat(signals("conf/app.conf", base, head))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("\"db.pool\""));
    }

    @Test
    void aChangedValueOrAMovedKeyIsNotNew() {
        assertThat(signals("conf/app.properties", "a.b=1\nc=2\n", "a.b=2\nc=2\n"))
                .isEmpty();
        assertThat(signals("conf/app.properties", "a.b=1\nc=2\n", "c=2\na.b=1\n"))
                .isEmpty();
        assertThat(signals("conf/app.yml", src("a:", "  b: 1"), src("a:", "  b: 2")))
                .isEmpty();
    }

    @Test
    void otherFilesAreNotConfig() {
        assertThat(signals("src/a/Foo.java", "class A {}\n", "class A { int b = 2; }\n"))
                .isEmpty();
    }
}
