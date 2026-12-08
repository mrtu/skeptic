package dev.joao.skeptic.index.internal.generate;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GenerationInputsTest {

    private final Map<Path, String> texts = new LinkedHashMap<>();

    private Path file(String path, String text) {
        Path p = Path.of("/src", path);
        texts.put(p, text);
        return p;
    }

    private GenerationInputs inputs() {
        return GenerationInputs.of(List.copyOf(texts.keySet()), texts);
    }

    @Test
    void takesSeedsPackageInfosAndTwoHopsOfImportsAndSamePackageNames() {
        Path info = file("m/package-info.java", "@Style package a.m;");
        Path otherInfo = file("x/package-info.java", "package x;");
        Path seed = file("m/Bloq.java", """
                package a.m;
                import a.dep.Owner;
                @Value.Immutable
                interface Bloq { Owner owner(); Kind kind(); }
                """);
        Path kind = file("m/Kind.java", "package a.m;\nenum Kind { A; Detail d; }");
        Path detail = file("m/Detail.java", "package a.m;\nclass Detail { Far far; }");
        Path far = file("m/Far.java", "package a.m;\nclass Far {}");
        Path owner = file("dep/Owner.java", "package a.dep;\nimport a.dep2.Team;\nclass Owner {}");
        Path team = file("dep2/Team.java", "package a.dep2;\nimport a.dep3.Org;\nclass Team {}");
        file("dep3/Org.java", "package a.dep3;\nclass Org {}");
        file("m/Unrelated.java", "package a.m;\nclass Unrelated {}");

        GenerationInputs inputs = inputs();

        assertThat(inputs.seeds()).isEqualTo(1);
        // Hop 1: Owner (import) and Kind (same package). Hop 2: Team (Owner's import) and Detail (Kind's name).
        // Org and Far are a third hop away. Unrelated is never named.
        assertThat(inputs.files()).containsExactly(info, otherInfo, seed, owner, kind, team, detail);
        assertThat(inputs.files()).doesNotContain(far);
        assertThat(inputs.styles()).isEmpty();
    }

    @Test
    void findsStyleAnnotationTypesToCompileFirst() {
        Path style = file("m/MyStyle.java", """
                package a.m;
                @Value.Style(typeImmutable = "*T")
                public @interface MyStyle {}
                """);
        file("m/Bloq.java", "package a.m;\n@MyStyle @Value.Immutable interface Bloq {}");
        GenerationInputs inputs = inputs();
        assertThat(inputs.styles()).containsExactly(style);
        assertThat(inputs.seeds()).isEqualTo(2);
    }

    @Test
    void hasNoSeedsWithoutImmutables() {
        file("m/Plain.java", "package a.m;\nclass Plain { String immutable; }");
        assertThat(inputs().seeds()).isZero();
    }

    @Test
    void resolvesNestedImportsToTheirFile() {
        Path seed = file("m/Bloq.java", "package a.m;\nimport a.dep.Outer.Inner;\n@Value.Immutable interface Bloq {}");
        Path outer = file("dep/Outer.java", "package a.dep;\nclass Outer { static class Inner {} }");
        assertThat(inputs().files()).containsExactly(seed, outer);
    }
}
