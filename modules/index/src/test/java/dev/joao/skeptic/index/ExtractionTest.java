package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/** Symbol ids (DESIGN §9.3) and reference kinds for the Java constructs the contract doesn't cover. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExtractionTest {

    static final CommitSha COMMIT = IndexFixture.sha('e');

    static final String SHAPES = """
            package io.x;

            import java.util.function.Supplier;

            public class Shapes {
                static final Supplier<String> NAME = () -> "shapes";
                static { Runnable r = () -> {}; }
                private final int size;
                public Shapes() { this(1); }
                public Shapes(int size) { this.size = size; }
                public int sum(int... values) { return values.length; }
                public String[][] grid(String[] row, java.util.List<String> names) { return null; }
                public void nest() {
                    Runnable outer = () -> { Runnable inner = () -> sum(); };
                    class Local { void run() {} }
                    Object o = new Base(2) { };
                    new Missing(3);
                    Missing.call(1, 2);
                    "text".noSuchMethod();
                }
            }

            class Base {
                Base(int x) {}
                void hello() {}
            }

            class Child extends Base {
                Child() { super(1); }
                @Override
                void hello() { super.hello(); }
            }
            """;

    static final String TYPES = """
            package io.x;

            enum Color {
                RED { @Override String label() { return "r"; } },
                BLUE;
                String label() { return name(); }
            }

            record Point(int x, int y) {
                Point { }
                int sum() { return x + y; }
            }

            @interface Marker {
                String value() default "";
            }

            interface Shape { double area(); }

            abstract class Polygon implements Shape { }

            class Square extends Polygon {
                public double area() { return 1; }
                @Override public String toString() { return "square"; }
            }
            """;

    private IndexFixture fixture;
    private SqliteCodeFacts facts;
    private IndexReport report;

    @BeforeAll
    void index(@TempDir Path temp) {
        fixture = new IndexFixture(temp);
        report = fixture.index(COMMIT, Map.of("a/Shapes.java", SHAPES, "b/c/Types.java", TYPES));
        facts = fixture.facts();
    }

    @AfterAll
    void close() {
        fixture.close();
    }

    private SymbolFact symbol(String id) {
        return facts.symbol(COMMIT, SymbolId.of(id)).orElseThrow(() -> new AssertionError("no symbol " + id));
    }

    private List<ReferenceFact> from(String id) {
        return facts.referencesFrom(COMMIT, SymbolId.of(id));
    }

    @Test
    void erasesArraysVarargsAndGenericParameters() {
        assertThat(symbol("io.x.Shapes#sum(int[])").signature()).isEqualTo("public int sum(int... values)");
        assertThat(symbol("io.x.Shapes#grid(java.lang.String[],java.util.List)").kind())
                .isEqualTo(SymbolKind.METHOD);
    }

    @Test
    void namesConstructorsByTheirTypeAndLinksThisAndSuperCalls() {
        assertThat(symbol("io.x.Shapes#Shapes()").name()).isEqualTo("<init>");
        assertThat(from("io.x.Shapes#Shapes()"))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(r -> r.target().value())
                .containsExactly("io.x.Shapes#Shapes(int)");
        assertThat(from("io.x.Child#Child()"))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(r -> r.target().value())
                .containsExactly("io.x.Base#Base(int)");
        assertThat(from("io.x.Child#hello()"))
                .filteredOn(r -> r.kind() == ReferenceKind.SUPER_CALL)
                .extracting(r -> r.target().value(), ReferenceFact::confidence)
                .containsExactly(tuple("io.x.Base#hello()", Confidence.RESOLVED));
        assertThat(facts.overrides(COMMIT, SymbolId.of("io.x.Child#hello()")))
                .containsExactly(SymbolId.of("io.x.Base#hello()"));
    }

    @Test
    void numbersLambdasInFieldsInitializersAndNestedLambdas() {
        assertThat(symbol("io.x.Shapes#NAME$lambda1").enclosing()).contains(SymbolId.of("io.x.Shapes#NAME"));
        assertThat(symbol("io.x.Shapes#<clinit>$lambda1").enclosing()).contains(SymbolId.of("io.x.Shapes"));
        SymbolFact inner = symbol("io.x.Shapes#nest()$lambda2");
        assertThat(inner.enclosing()).contains(SymbolId.of("io.x.Shapes#nest()$lambda1"));
        assertThat(from("io.x.Shapes#nest()$lambda1"))
                .filteredOn(r -> r.kind() == ReferenceKind.CONTAINS_LAMBDA)
                .extracting(r -> r.target().value())
                .containsExactly("io.x.Shapes#nest()$lambda2");
        assertThat(from("io.x.Shapes#nest()$lambda2"))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(r -> r.target().value())
                .containsExactly("io.x.Shapes#sum(int[])");
        assertThat(from("io.x.Shapes#nest()"))
                .filteredOn(r -> r.kind() == ReferenceKind.CONTAINS_LAMBDA)
                .extracting(r -> r.target().value(), ReferenceFact::line, ReferenceFact::column)
                .containsExactly(tuple("io.x.Shapes#nest()$lambda1", 14, 29));
    }

    @Test
    void linksLocalAndAnonymousClassesAndTheSuperclassConstructor() {
        assertThat(symbol("io.x.Shapes$1Local").enclosing()).contains(SymbolId.of("io.x.Shapes#nest()"));
        assertThat(symbol("io.x.Shapes$1").kind()).isEqualTo(SymbolKind.ANONYMOUS_CLASS);
        List<ReferenceFact> nest = from("io.x.Shapes#nest()");
        assertThat(nest)
                .filteredOn(r -> r.kind() == ReferenceKind.CONTAINS_CLASS)
                .extracting(r -> r.target().value(), ReferenceFact::line)
                .containsExactly(tuple("io.x.Shapes$1Local", 15), tuple("io.x.Shapes$1", 16));
        assertThat(nest)
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(r -> r.target().value(), ReferenceFact::line, ReferenceFact::confidence)
                .containsExactly(
                        tuple("io.x.Base#Base(int)", 16, Confidence.RESOLVED),
                        tuple("?#Missing(1)", 17, Confidence.NAME));
    }

    @Test
    void recordsUnresolvedCallsByNameAndArity() {
        assertThat(from("io.x.Shapes#nest()"))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL && r.confidence() == Confidence.NAME)
                .extracting(r -> r.target().value(), ReferenceFact::line)
                .containsExactly(tuple("?#call(2)", 18), tuple("?#noSuchMethod(0)", 19));
        // Missing.call has an unknown receiver. "text".noSuchMethod() is on java.lang.String, a library type
        assertThat(report.unresolvedTypes()).containsEntry("java.lang", 1).containsKey("(unknown)");
    }

    @Test
    void recordsFieldAccessAndTypeUses() {
        assertThat(from("io.x.Shapes#Shapes(int)"))
                .filteredOn(r -> r.kind() == ReferenceKind.FIELD_ACCESS)
                .extracting(
                        r -> r.target().value(), ReferenceFact::line, ReferenceFact::column, ReferenceFact::endColumn)
                .containsExactly(tuple("io.x.Shapes#size", 10, 36, 40));
        assertThat(from("io.x.Shapes#NAME"))
                .filteredOn(r -> r.kind() == ReferenceKind.TYPE_USE)
                .extracting(r -> r.target().value())
                .containsExactly("java.util.function.Supplier", "java.lang.String");
        // new Base(2) {...} is a constructor call, not a type use of Base
        assertThat(facts.referencesTo(COMMIT, SymbolId.of("io.x.Base")))
                .extracting(ReferenceFact::kind, ReferenceFact::line)
                .containsExactly(tuple(ReferenceKind.TYPE_USE, 28));
    }

    @Test
    void declaresEnumsRecordsAndAnnotationTypes() {
        assertThat(symbol("io.x.Color").kind()).isEqualTo(SymbolKind.ENUM);
        assertThat(symbol("io.x.Color#RED").kind()).isEqualTo(SymbolKind.FIELD);
        assertThat(symbol("io.x.Color$1").enclosing()).contains(SymbolId.of("io.x.Color#RED"));
        assertThat(facts.overrides(COMMIT, SymbolId.of("io.x.Color$1#label()")))
                .containsExactly(SymbolId.of("io.x.Color#label()"));
        assertThat(symbol("io.x.Point").kind()).isEqualTo(SymbolKind.RECORD);
        assertThat(symbol("io.x.Point#x").kind()).isEqualTo(SymbolKind.FIELD);
        assertThat(symbol("io.x.Point#Point(int,int)").kind()).isEqualTo(SymbolKind.CONSTRUCTOR);
        assertThat(from("io.x.Point#sum()"))
                .filteredOn(r -> r.kind() == ReferenceKind.FIELD_ACCESS)
                .extracting(r -> r.target().value())
                .containsExactly("io.x.Point#x", "io.x.Point#y");
        assertThat(symbol("io.x.Marker").kind()).isEqualTo(SymbolKind.ANNOTATION);
        assertThat(symbol("io.x.Marker#value()").kind()).isEqualTo(SymbolKind.METHOD);
    }

    @Test
    void overridesSkipSupertypesThatDoNotDeclareTheMethod() {
        // Polygon doesn't declare area(), so Square#area() overrides Shape#area() directly
        assertThat(facts.overrides(COMMIT, SymbolId.of("io.x.Square#area()")))
                .containsExactly(SymbolId.of("io.x.Shape#area()"));
        assertThat(facts.overriddenBy(COMMIT, SymbolId.of("io.x.Shape#area()")))
                .containsExactly(SymbolId.of("io.x.Square#area()"));
        assertThat(facts.overrides(COMMIT, SymbolId.of("io.x.Square#toString()")))
                .containsExactly(SymbolId.of("java.lang.Object#toString()"));
    }

    @Test
    void reportsCompileErrorsWithTheirFile() {
        assertThat(report.compileErrors()).isPositive();
        assertThat(fixture.store().compileErrors(COMMIT, 100))
                .extracting(e -> e.path().value(), e -> e.line())
                .contains(tuple("a/Shapes.java", 17), tuple("a/Shapes.java", 18), tuple("a/Shapes.java", 19));
        assertThat(report.files()).isEqualTo(2);
    }

    @Test
    void positionsNamesForGoToDefinition() {
        SymbolFact grid = symbol("io.x.Shapes#grid(java.lang.String[],java.util.List)");
        assertThat(grid.namePosition().line()).isEqualTo(12);
        assertThat(grid.namePosition().column()).isEqualTo(23);
        assertThat(grid.namePosition().endColumn()).isEqualTo(27);
        assertThat(facts.referenceAt(COMMIT, grid.location().path(), 14, 57))
                .hasValueSatisfying(r -> assertThat(r.target().value()).isEqualTo("io.x.Shapes#sum(int[])"));
        assertThat(facts.symbolAt(COMMIT, grid.location().path(), 14, 57))
                .contains(SymbolId.of("io.x.Shapes#nest()$lambda2"));
    }
}
