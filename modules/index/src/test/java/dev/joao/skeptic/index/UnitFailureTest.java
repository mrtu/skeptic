package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import dev.joao.skeptic.index.internal.extract.UnitVisitors;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A bad unit costs that unit, never the commit (FIX-15 I-1, I-2, I-5): ids built from source text never hold
 * whitespace, an exception or a {@code StackOverflowError} in one unit becomes a note, and a type declared twice
 * keeps its first declaration.
 */
class UnitFailureTest {

    private static final CommitSha ONE = IndexFixture.sha('1');

    private static final String GOOD = "package g; class Good { void fine() {} }";

    @TempDir
    Path temp;

    private IndexFixture fixture;

    @BeforeEach
    void open() {
        fixture = new IndexFixture(temp);
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    private List<String> symbolIds(CommitSha commit) {
        try (Stream<SymbolFact> symbols = fixture.facts().symbols(commit)) {
            return symbols.map(s -> s.id().value()).toList();
        }
    }

    private List<String> referenceTargets(CommitSha commit) {
        try (Stream<ReferenceFact> references = fixture.facts().references(commit)) {
            return references.map(r -> r.target().value()).toList();
        }
    }

    @Test
    void anAnnotatedUnresolvedConstructorIsNamedFromItsNameNode() {
        IndexReport report = fixture.index(ONE, Map.of("a/A.java", """
                        package a;
                        class A {
                            Object make() { return new @T Missing(); }
                            Object qualified() { return new @T x.y.Gone<String>(1); }
                        }
                        """, "g/Good.java", GOOD));

        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(fixture.facts().referencesFrom(ONE, SymbolId.of("a.A#make()")))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(r -> r.target().value(), ReferenceFact::confidence)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("?#Missing(0)", Confidence.NAME));
        assertThat(fixture.facts().referencesFrom(ONE, SymbolId.of("a.A#qualified()")))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(r -> r.target().value())
                .containsExactly("?#Gone(1)");
    }

    @Test
    void anAnnotatedParameterOfAnUnboundMethodIsErasedFromItsTypeNodes() {
        // Missing is unresolved, so JDT gives no method binding, and the id falls back to the parameter types
        IndexReport report = fixture.index(ONE, Map.of("a/A.java", """
                        package a;
                        class A {
                            void grid(@Ann String @Ann [] [] rows, java.util.@Ann List<@Ann String> names, int... n) {}
                            void broken(Missing m, @Ann Missing @Ann [] ms) {}
                        }
                        @interface Ann {}
                        """));

        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(symbolIds(ONE))
                .contains("a.A#grid(java.lang.String[][],java.util.List,int[])")
                .allSatisfy(id -> assertThat(id).doesNotContainAnyWhitespaces())
                .anySatisfy(id -> assertThat(id).startsWith("a.A#broken("));
    }

    @Test
    void aUnitWhoseExtractionThrowsBecomesANoteAndLeavesNoRows() {
        UnitVisitor failing = context -> {
            if (context.path().value().startsWith("bad/")) {
                throw new IllegalArgumentException("whitespace in symbol id: x y");
            }
        };
        IndexReport report = indexWith(
                failing, Map.of("bad/Bad.java", "package bad; class Bad { void m() { m(); } }", "g/Good.java", GOOD));

        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(report.error())
                .hasValueSatisfying(note -> assertThat(note)
                        .contains("bad/Bad.java")
                        .contains("IllegalArgumentException")
                        .contains("whitespace in symbol id"));
        assertThat(symbolIds(ONE)).containsExactlyInAnyOrder("g.Good", "g.Good#fine()");
        assertThat(referenceTargets(ONE)).isEmpty();
        assertThat(report.files()).isEqualTo(2);
    }

    @Test
    void skippedUnitsAreCountedInTheReportAndTheStatus() {
        UnitVisitor failing = context -> {
            if (context.path().value().startsWith("bad/")) {
                throw new IllegalArgumentException("bad unit");
            }
        };
        IndexReport report = indexWith(
                failing,
                Map.of(
                        "bad/One.java", "package bad; class One {}",
                        "bad/Two.java", "package bad; class Two {}",
                        "g/Good.java", GOOD));

        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(report.skippedUnits()).isEqualTo(2);
        assertThat(report.status().skippedUnits()).isEqualTo(2);
        assertThat(fixture.facts().status(ONE))
                .hasValueSatisfying(s -> assertThat(s.skippedUnits()).isEqualTo(2));
    }

    @Test
    void aCleanRunSkipsNoUnits() {
        IndexReport report = fixture.index(ONE, Map.of("g/Good.java", GOOD));

        assertThat(report.skippedUnits()).isZero();
        assertThat(fixture.facts().status(ONE))
                .hasValueSatisfying(s -> assertThat(s.skippedUnits()).isZero());
    }

    @Test
    void aStackOverflowInOneUnitBecomesANote() {
        UnitVisitor overflowing = context -> {
            if (context.path().value().startsWith("deep/")) {
                throw new StackOverflowError();
            }
        };
        IndexReport report =
                indexWith(overflowing, Map.of("deep/Deep.java", "package deep; class Deep {}", "g/Good.java", GOOD));

        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.error())
                .hasValueSatisfying(
                        note -> assertThat(note).contains("deep/Deep.java").contains("StackOverflowError"));
        assertThat(symbolIds(ONE)).containsExactlyInAnyOrder("g.Good", "g.Good#fine()");
    }

    @Test
    void aVeryLongCallChainNeverEscapesIndex() {
        StringBuilder chain = new StringBuilder("package deep; class Deep { Deep a() { return this; } void m() { this");
        chain.append(".a()".repeat(20_000)).append("; } }");

        IndexReport[] report = new IndexReport[1];
        assertThatCode(() ->
                        report[0] = fixture.index(ONE, Map.of("deep/Deep.java", chain.toString(), "g/Good.java", GOOD)))
                .doesNotThrowAnyException();

        // The bind thread's stack holds JDT's recursion, so the chain is indexed like any other code
        assertThat(report[0].state()).as(report[0].error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(symbolIds(ONE)).contains("g.Good#fine()", "deep.Deep#m()");
        assertThat(fixture.facts().referencesFrom(ONE, SymbolId.of("deep.Deep#m()")))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .hasSize(20_000);
    }

    @Test
    void aStackOverflowInTheBindFailsTheRunWithItsReason() {
        assertThatThrownBy(() -> JavaIndexer.onBindThread(() -> {
                    throw new StackOverflowError();
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("StackOverflowError");
        assertThatThrownBy(() -> JavaIndexer.onBindThread(() -> {
                    throw new IllegalArgumentException("bad");
                }))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("bad");
    }

    @Test
    void aTypeDeclaredInTwoFilesKeepsTheFirstAndNotesTheSecond() {
        IndexReport report = fixture.index(
                ONE,
                Map.of(
                        "a/X.java", "package p; public class X { void first(String s) {} }",
                        "b/X.java", "package p; public class X { void second(@Ann String @Ann [] s) {} }",
                        "p/Ann.java", "package p; @interface Ann {}"));

        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(report.error())
                .hasValueSatisfying(note ->
                        assertThat(note).contains("p.X").contains("a/X.java").contains("b/X.java"));
        assertThat(fixture.facts().symbol(ONE, SymbolId.of("p.X")))
                .hasValueSatisfying(x -> assertThat(x.location().path().value()).isEqualTo("a/X.java"));
        assertThat(symbolIds(ONE))
                .filteredOn(id -> id.startsWith("p.X#"))
                .containsExactly("p.X#first(java.lang.String)");
    }

    /**
     * A type skipped because another file declared its id loses its members and the calls made from them, as a
     * failed unit does, so it counts as skipped and the status says the index is incomplete (F18-3).
     */
    @Test
    void aFileWhoseTypeAnotherFileDeclaredCountsAsSkipped() {
        IndexReport report = fixture.index(
                ONE,
                Map.of(
                        "a/X.java", "package p; public class X { void first() {} }",
                        "b/X.java", "package p; public class X { void second() { first(); } } class Y {}",
                        "c/X.java", "package p; public class X { void third() {} }",
                        "g/Good.java", GOOD));

        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        assertThat(report.skippedUnits())
                .as("one per file with a duplicate type")
                .isEqualTo(2);
        assertThat(fixture.facts().status(ONE))
                .hasValueSatisfying(s -> assertThat(s.skippedUnits()).isEqualTo(2));
        assertThat(fixture.facts().symbol(ONE, SymbolId.of("p.Y")))
                .as("the file's other types stay")
                .isPresent();
    }

    private IndexReport indexWith(UnitVisitor visitor, Map<String, String> sources) {
        List<UnitVisitor> visitors = new ArrayList<>(UnitVisitors.defaults());
        visitors.add(visitor);
        JavaIndexer indexer = new JavaIndexer(
                fixture.database.dataSource(),
                new ScriptedProcessRunner(),
                fixture.clock,
                IndexerConfig.jdkOnly(temp.resolve("work")),
                visitors);
        return indexer.index(ONE, fixture.tree("tree", sources));
    }
}
