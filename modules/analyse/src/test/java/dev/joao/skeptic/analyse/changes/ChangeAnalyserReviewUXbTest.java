package dev.joao.skeptic.analyse.changes;

import static dev.joao.skeptic.analyse.changes.Scenario.src;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

/** Cases from the wave UXb review of the changes stage (F26-1 to F26-4). */
class ChangeAnalyserReviewUXbTest {
    private static final String FOO = "polymon/services/Foo.java";
    private static final int METHODS = 6_000;

    // --- F26-1: near linear in the symbols of a change

    /** A class of {@link #METHODS} one-line methods, each written by {@code method}. */
    private static String manyMethods(IntFunction<String> method) {
        StringBuilder file = new StringBuilder("class Foo {\n");
        for (int i = 0; i < METHODS; i++) {
            file.append(method.apply(i)).append('\n');
        }
        return file.append("}\n").toString();
    }

    /**
     * Every method line removed and every method line added, in one hunk. Written by hand: the fake's LCS diff needs
     * memory quadratic in the lines.
     */
    private static PrDiff everyMethodReplaced(Scenario s, IntFunction<String> before, IntFunction<String> after) {
        List<DiffLine> lines = new ArrayList<>();
        for (int i = 0; i < METHODS; i++) {
            lines.add(DiffLine.removed(i + 2, before.apply(i)));
        }
        for (int i = 0; i < METHODS; i++) {
            lines.add(DiffLine.added(i + 2, after.apply(i)));
        }
        RepoPath path = RepoPath.of(FOO);
        FileDiff file = new FileDiff(
                ChangeType.MODIFIED,
                Optional.of(path),
                Optional.of(path),
                Optional.of("100644"),
                Optional.of("100644"),
                0,
                false,
                List.of(new Hunk(2, METHODS, 2, METHODS, lines)));
        return new PrDiff(s.base, s.head, List.of(file));
    }

    private static void writeMethods(Scenario.Side side, String prefix) {
        side.type("a.Foo", FOO, 1, METHODS + 2, "class Foo");
        for (int i = 0; i < METHODS; i++) {
            side.method("a.Foo#" + prefix + i + "()", i + 2, i + 2, "void " + prefix + i + "()");
        }
    }

    @Test
    void removedAndAddedMethodsArePairedInNearLinearTime() {
        IntFunction<String> before = i -> "  void m" + i + "() { a(" + i + "); }";
        IntFunction<String> after = i -> "  void n" + i + "() { b(" + i + "); }";
        Scenario s = Scenario.of(Map.of(FOO, manyMethods(before)), Map.of(FOO, manyMethods(after)));
        writeMethods(s.base(), "m");
        writeMethods(s.head(), "n");
        PrDiff diff = everyMethodReplaced(s, before, after);

        // Trying every head symbol for every base one took 3.7 s here at this size, 0.28 s at a quarter of it
        ChangeSet changes = assertTimeoutPreemptively(Duration.ofMillis(2_500), () -> s.analyse(diff));

        assertThat(changes.symbols()).hasSize(2 * METHODS);
        assertThat(changes.symbols())
                .filteredOn(c -> c.kinds().contains(ChangeKind.REMOVED))
                .hasSize(METHODS);
        assertThat(changes.symbols())
                .filteredOn(c -> c.kinds().contains(ChangeKind.ADDED))
                .hasSize(METHODS);
    }

    @Test
    void theChangedMethodsOfOneClassAreReadInNearLinearTime() {
        IntFunction<String> before = i -> "  void m" + i + "() { a(" + i + "); }";
        IntFunction<String> after = i -> "  void m" + i + "() { b(" + i + "); }";
        Scenario s = Scenario.of(Map.of(FOO, manyMethods(before)), Map.of(FOO, manyMethods(after)));
        writeMethods(s.base(), "m");
        writeMethods(s.head(), "m");
        PrDiff diff = everyMethodReplaced(s, before, after);

        // Walking the whole file for each declaration's nested members took 3.6 s here
        ChangeSet changes = assertTimeoutPreemptively(Duration.ofMillis(2_500), () -> s.analyse(diff));

        assertThat(changes.symbols())
                .hasSize(METHODS)
                .allSatisfy(c -> assertThat(c.kinds()).containsExactly(ChangeKind.BODY));
    }

    // --- F26-2: members of a moved type

    @Test
    void membersOfAMovedTypePairByMemberIdEvenWithoutABody() {
        String body = src(
                "abstract class Repo {",
                "  abstract java.util.List<String> findAll();",
                "  abstract long count();",
                "  int size;",
                "}");
        String base = src("package a;", "import x.One;", "import x.Two;", "import x.Three;", "import x.Four;") + body;
        String head = src("package b;", "import y.One;", "import y.Two;", "import y.Three;", "import y.Four;")
                + body.replace("String", "Object");
        Scenario s = Scenario.of(Map.of("a/Repo.java", base), Map.of("b/Repo.java", head));
        for (String pkg : List.of("a", "b")) {
            Scenario.Side side = pkg.equals("a") ? s.base() : s.head();
            side.type(pkg + ".Repo", pkg + "/Repo.java", 6, 10, "abstract class Repo")
                    .method(pkg + ".Repo#findAll()", 7, 7, "abstract java.util.List<String> findAll()")
                    .method(pkg + ".Repo#count()", 8, 8, "abstract long count()")
                    .field(pkg + ".Repo#size", 9, 9, "int size");
        }
        assertThat(s.diff().files())
                .extracting(FileDiff::change)
                .as("git pairs no rename, so every line is touched")
                .containsExactlyInAnyOrder(ChangeType.DELETED, ChangeType.ADDED);

        ChangeSet changes = s.analyse();

        assertThat(changes.symbols())
                .extracting(
                        c -> c.baseId().map(SymbolId::value), c -> c.headId().map(SymbolId::value), c -> c.kinds())
                .containsExactlyInAnyOrder(
                        tuple(Optional.of("a.Repo"), Optional.of("b.Repo"), java.util.Set.of(ChangeKind.MOVED)),
                        tuple(
                                Optional.of("a.Repo#findAll()"),
                                Optional.of("b.Repo#findAll()"),
                                java.util.Set.of(ChangeKind.MOVED)),
                        tuple(
                                Optional.of("a.Repo#count()"),
                                Optional.of("b.Repo#count()"),
                                java.util.Set.of(ChangeKind.MOVED)),
                        tuple(
                                Optional.of("a.Repo#size"),
                                Optional.of("b.Repo#size"),
                                java.util.Set.of(ChangeKind.MOVED)));
    }

    @Test
    void aMemberOfAMovedTypeThatChangedKeepsItsOtherKinds() {
        String base = src(
                "package a;",
                "import x.One;",
                "import x.Two;",
                "import x.Three;",
                "import x.Four;",
                "class Repo {",
                "  long count() { return 1; }",
                "  Repo() {}",
                "}");
        String head = src(
                "package b;",
                "import y.Five;",
                "import y.Six;",
                "import y.Seven;",
                "import y.Eight;",
                "class Repo {",
                "  long count() { return 2; }",
                "  Repo() {}",
                "}");
        Scenario s = Scenario.of(Map.of("a/Repo.java", base), Map.of("b/Repo.java", head));
        for (String pkg : List.of("a", "b")) {
            Scenario.Side side = pkg.equals("a") ? s.base() : s.head();
            side.type(pkg + ".Repo", pkg + "/Repo.java", 6, 9, "class Repo")
                    .method(pkg + ".Repo#count()", 7, 7, "long count()")
                    .constructor(pkg + ".Repo#<init>()", 8, 8, "Repo()");
        }

        ChangeSet changes = s.analyse();

        assertThat(changes.symbols())
                .extracting(c -> c.id().value(), c -> c.kinds())
                .containsExactlyInAnyOrder(
                        tuple("b.Repo", java.util.Set.of(ChangeKind.MOVED)),
                        tuple("b.Repo#count()", java.util.Set.of(ChangeKind.MOVED, ChangeKind.BODY)),
                        tuple("b.Repo#<init>()", java.util.Set.of(ChangeKind.MOVED)));
    }

    // --- F26-3: block comments outside every declaration

    @Test
    void aLineInsideABlockCommentAboveTheTypesTouchesNothing() {
        String base = src(
                "/*",
                " * Copyright 2025 Example",
                " * Licensed under the Apache License",
                " */",
                "package a;",
                "",
                "class Foo {",
                "  int x() { return 1; }",
                "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("2025", "2026")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Foo", FOO, 7, 9, "class Foo").method("a.Foo#x()", 8, 8, "int x()");
        }

        assertThat(s.analyse().symbols()).isEmpty();
    }

    @Test
    void codeAfterABlockCommentClosesStillTouchesTheTypes() {
        String base = src("/* licence", " */ import x.A;", "", "class Foo {", "  A a() { return null; }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("x.A", "y.A")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Foo", FOO, 4, 6, "class Foo").method("a.Foo#a()", 5, 5, "A a()");
        }

        assertThat(s.analyse().symbols())
                .extracting(c -> c.id().value(), c -> c.kinds())
                .containsExactly(tuple("a.Foo", java.util.Set.of(ChangeKind.BODY)));
    }

    @Test
    void aCommentOpenerInsideAStringIsNoComment() {
        String base = src(
                "package a;",
                "class Foo {",
                "  String open = \"/*\";",
                "}",
                ";",
                "class Bar {",
                "  int y() { return 2; }",
                "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("}\n;\n", "}\n;;\n")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Foo", FOO, 2, 4, "class Foo")
                    .field("a.Foo#open", 3, 3, "String open")
                    .type("a.Bar", FOO, 6, 8, "class Bar")
                    .method("a.Bar#y()", 7, 7, "int y()");
        }

        assertThat(s.analyse().symbols()).extracting(c -> c.id().value()).containsExactly("a.Foo", "a.Bar");
    }

    // --- F26-4: declarations sharing a line

    @Test
    void aRecordMadePublicIsAVisibilityChangeOfTheRecord() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "record P(int x, int y) {}")),
                Map.of(FOO, src("package a;", "public record P(int x, int y) {}")));
        s.base()
                .type("a.P", FOO, 2, 2, "record P")
                .field("a.P#x", 2, 2, "int x")
                .field("a.P#y", 2, 2, "int y");
        s.head()
                .type("a.P", FOO, 2, 2, "public record P")
                .field("a.P#x", 2, 2, "int x")
                .field("a.P#y", 2, 2, "int y");

        assertThat(s.analyse().symbols())
                .extracting(c -> c.id().value(), c -> c.kinds())
                .containsExactly(tuple("a.P", java.util.Set.of(ChangeKind.VISIBILITY)));
    }

    @Test
    void anEnumConstantNamedInAnEarlierConstantsArgumentsIsFoundAtItsOwnDeclaration() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "enum Mode {", "  A(Other.B), B(1);", "  Mode(Object v) {}", "}")),
                Map.of(FOO, src("package a;", "enum Mode {", "  A(Other.B), B(2);", "  Mode(Object v) {}", "}")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Mode", FOO, 2, 5, "enum Mode")
                    .field("a.Mode#A", 3, 3, "A")
                    .field("a.Mode#B", 3, 3, "B")
                    .constructor("a.Mode#<init>(java.lang.Object)", 4, 4, "Mode(Object v)");
        }

        assertThat(s.analyse().symbols())
                .extracting(c -> c.id().value(), c -> c.kinds())
                .containsExactly(tuple("a.Mode#B", java.util.Set.of(ChangeKind.BODY)));
    }

    @Test
    void siblingsOnOneLineAreEnclosedByTheirTypeAsTheIndexWritesThem() {
        String file = src("enum Mode {", "  ON, OFF;", "  void m() { run(() -> 1); }", "}");
        Scenario s = Scenario.of(Map.of(FOO, file), Map.of(FOO, file));
        s.base()
                .type("a.Mode", FOO, 1, 4, "enum Mode")
                .field("a.Mode#ON", 2, 2, "ON")
                .field("a.Mode#OFF", 2, 2, "OFF")
                .method("a.Mode#m()", 3, 3, "void m()")
                .lambda("a.Mode#m()$lambda1", 3, 3);

        assertThat(s.facts.symbolsIn(s.base, RepoPath.of(FOO)))
                .extracting(f -> f.id().value(), f -> f.enclosing().map(SymbolId::value))
                .containsExactlyInAnyOrder(
                        tuple("a.Mode", Optional.empty()),
                        tuple("a.Mode#ON", Optional.of("a.Mode")),
                        tuple("a.Mode#OFF", Optional.of("a.Mode")),
                        tuple("a.Mode#m()", Optional.of("a.Mode")),
                        tuple("a.Mode#m()$lambda1", Optional.of("a.Mode#m()")));
    }
}
