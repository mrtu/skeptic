package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.NewDependencyDetector;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class NewDependencyDetectorTest {
    private static List<Signal> signals(String path, String base, String head) {
        return Pr.of(Map.of(path, base), Map.of(path, head)).signals(new NewDependencyDetector());
    }

    private static String lock(String... artifacts) {
        StringBuilder out = new StringBuilder("{\n  \"version\": \"2\",\n  \"artifacts\": {\n");
        for (int i = 0; i < artifacts.length; i++) {
            out.append("    \"").append(artifacts[i]).append("\": {\"version\": \"1\"}");
            out.append(i + 1 < artifacts.length ? ",\n" : "\n");
        }
        return out.append("  }\n}\n").toString();
    }

    @Test
    void aNewArtifactInTheMavenLockFileIsASignal() {
        List<Signal> signals = signals(
                "maven_install.json",
                lock("com.google.guava:guava"),
                lock("com.google.guava:guava", "org.example:lib:jar:sources"));

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("new-dependency");
            assertThat(s.message()).contains("\"org.example:lib\"");
            assertThat(s.line()).isEqualTo(OptionalInt.of(5));
        });
    }

    @Test
    void aVersionChangeIsNotNew() {
        String base = lock("com.google.guava:guava");
        String head = base.replace("\"1\"", "\"2\"");

        assertThat(signals("maven_install.json", base, head)).isEmpty();
    }

    @Test
    void aThirdPartyLabelNewToABuildFileIsASignal() {
        String base = src("java_library(", "    name = \"a\",", "    deps = [\"@maven//:guava\", \"//x:y\"],", ")");
        String head = src(
                "java_library(",
                "    name = \"a\",",
                "    deps = [\"@maven//:guava\", \"//x:y\", \"//x:z\",",
                "        \"@maven//:org_example_lib\"],",
                ")");

        assertThat(signals("lib/BUILD.bazel", base, head)).singleElement().satisfies(s -> {
            assertThat(s.message()).contains("\"@maven//:org_example_lib\"");
            assertThat(s.line()).isEqualTo(OptionalInt.of(4));
        });
    }

    @Test
    void aMavenCoordinateNewToAModuleFileIsASignalAndABumpIsNot() {
        String base = src("maven.install(artifacts = [", "    \"com.google.guava:guava:31.0\",", "])");
        String bumped = base.replace("31.0", "32.0");
        String added = src(
                "maven.install(artifacts = [",
                "    \"com.google.guava:guava:31.0\",",
                "    \"org.example:lib:1.0\",",
                "])");

        assertThat(signals("MODULE.bazel", base, bumped)).isEmpty();
        assertThat(signals("MODULE.bazel", base, added))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("\"org.example:lib\""));
    }

    @Test
    void aNewPackageInPackageJsonIsASignal() {
        String base = "{\n  \"dependencies\": {\"react\": \"18\"}\n}\n";
        String head = "{\n  \"dependencies\": {\"react\": \"18\"},\n  \"devDependencies\": {\"vitest\": \"1\"}\n}\n";

        assertThat(signals("web/package.json", base, head))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("\"vitest\""));
        assertThat(signals("web/package.json", base, base.replace("18", "19"))).isEmpty();
    }

    @Test
    void anUnparseableLockFileIsANoteNotASignalForEverything() {
        Pr pr = Pr.of(Map.of("maven_install.json", "{ not json\n"), Map.of("maven_install.json", lock("a:b")));

        SignalReport report = pr.run(new NewDependencyDetector());

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("new-dependency").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.PARTIAL);
    }
}
