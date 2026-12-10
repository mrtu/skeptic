package dev.joao.skeptic.analyse.changes;

import static dev.joao.skeptic.analyse.changes.Scenario.src;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Cases from the wave UXa review of the changes stage (ANA1-1 to ANA1-10). */
class ChangeAnalyserEdgeTest {
    private static final String FOO = "polymon/services/Foo.java";

    private static ChangedSymbol only(ChangeSet changes) {
        assertThat(changes.symbols()).hasSize(1);
        return changes.symbols().getFirst();
    }

    // --- ANA1-1: more than one symbol may own a line

    @Test
    void anEnumConstantAddedOnASharedLineIsAddedAlone() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "enum Mode {", "  ON, OFF;", "}")),
                Map.of(FOO, src("package a;", "enum Mode {", "  ON, OFF, AUTO;", "}")));
        s.base()
                .type("a.Mode", FOO, 2, 4, "enum Mode")
                .field("a.Mode#ON", 3, 3, "ON")
                .field("a.Mode#OFF", 3, 3, "OFF");
        s.head()
                .type("a.Mode", FOO, 2, 4, "enum Mode")
                .field("a.Mode#ON", 3, 3, "ON")
                .field("a.Mode#OFF", 3, 3, "OFF")
                .field("a.Mode#AUTO", 3, 3, "AUTO");

        ChangedSymbol auto = only(s.analyse());

        assertThat(auto.headId()).contains(SymbolId.of("a.Mode#AUTO"));
        assertThat(auto.kinds()).containsExactly(ChangeKind.ADDED);
    }

    @Test
    void aRecordComponentRetypedOnASharedLineIsTheOneChanged() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "record P(int x, int y) {}")),
                Map.of(FOO, src("package a;", "record P(int x, long y) {}")));
        s.base()
                .type("a.P", FOO, 2, 2, "record P")
                .field("a.P#x", 2, 2, "int x")
                .field("a.P#y", 2, 2, "int y");
        s.head()
                .type("a.P", FOO, 2, 2, "record P")
                .field("a.P#x", 2, 2, "int x")
                .field("a.P#y", 2, 2, "long y");

        ChangedSymbol y = only(s.analyse());

        assertThat(y.id()).isEqualTo(SymbolId.of("a.P#y"));
        assertThat(y.kinds()).containsExactly(ChangeKind.SIGNATURE);
    }

    @Test
    void anInitialiserChangedOnASharedFieldDeclarationIsThatFieldsBody() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "class Foo {", "  int a = 1, b = 2;", "}")),
                Map.of(FOO, src("package a;", "class Foo {", "  int a = 1, b = 3;", "}")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Foo", FOO, 2, 4, "class Foo")
                    .field("a.Foo#a", 3, 3, "int a")
                    .field("a.Foo#b", 3, 3, "int b");
        }

        ChangedSymbol b = only(s.analyse());

        assertThat(b.id()).isEqualTo(SymbolId.of("a.Foo#b"));
        assertThat(b.kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void enumConstantArgumentsOnASharedLineAreTheirBody() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "enum Mode {", "  ON(1), OFF(2);", "  Mode(int v) {}", "}")),
                Map.of(FOO, src("package a;", "enum Mode {", "  ON(1), OFF(3);", "  Mode(int v) {}", "}")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Mode", FOO, 2, 5, "enum Mode")
                    .field("a.Mode#ON", 3, 3, "ON")
                    .field("a.Mode#OFF", 3, 3, "OFF")
                    .constructor("a.Mode#<init>(int)", 4, 4, "Mode(int v)");
        }

        ChangedSymbol off = only(s.analyse());

        assertThat(off.id()).isEqualTo(SymbolId.of("a.Mode#OFF"));
        assertThat(off.kinds()).containsExactly(ChangeKind.BODY);
    }

    // --- ANA1-2: overloads touched by one hunk are paired by content

    @Test
    void aRetypedOverloadPairsWithTheHeadOverloadOfEqualBodyNotTheSmallestId() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("class Foo {", "  int foo(int a) {", "    return a;", "  }", "}")),
                Map.of(
                        FOO,
                        src(
                                "class Foo {",
                                "  int foo(long a) {",
                                "    return a;",
                                "  }",
                                "",
                                "  int foo(Object a) {",
                                "    return 0;",
                                "  }",
                                "}")));
        s.base().type("a.Foo", FOO, 1, 5, "class Foo").method("a.Foo#foo(int)", 2, 4, "int foo(int a)");
        s.head()
                .type("a.Foo", FOO, 1, 9, "class Foo")
                .method("a.Foo#foo(long)", 2, 4, "int foo(long a)")
                .method("a.Foo#foo(java.lang.Object)", 6, 8, "int foo(Object a)");

        List<ChangedSymbol> symbols = s.analyse().symbols();

        assertThat(symbols)
                .extracting(c -> c.baseId().map(SymbolId::value).orElse("-"), c -> c.id().value(), ChangedSymbol::kinds)
                .containsExactlyInAnyOrder(
                        tuple("a.Foo#foo(int)", "a.Foo#foo(long)", Set.of(ChangeKind.SIGNATURE)),
                        tuple("-", "a.Foo#foo(java.lang.Object)", Set.of(ChangeKind.ADDED)));
    }

    @Test
    void withNoEqualBodyTheNearestOverloadIsPaired() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("class Foo {", "  int foo(int a) {", "    return a;", "  }", "}")),
                Map.of(
                        FOO,
                        src(
                                "class Foo {",
                                "  int foo(long a) {",
                                "    return 1;",
                                "  }",
                                "",
                                "  int foo(Object a) {",
                                "    return 2;",
                                "  }",
                                "}")));
        s.base().type("a.Foo", FOO, 1, 5, "class Foo").method("a.Foo#foo(int)", 2, 4, "int foo(int a)");
        s.head()
                .type("a.Foo", FOO, 1, 9, "class Foo")
                .method("a.Foo#foo(long)", 2, 4, "int foo(long a)")
                .method("a.Foo#foo(java.lang.Object)", 6, 8, "int foo(Object a)");

        List<ChangedSymbol> symbols = s.analyse().symbols();

        // foo(java.lang.Object) sorts first by id, but foo(long) is where foo(int) was
        assertThat(symbols)
                .extracting(c -> c.baseId().map(SymbolId::value).orElse("-"), c -> c.id().value())
                .containsExactlyInAnyOrder(
                        tuple("a.Foo#foo(int)", "a.Foo#foo(long)"), tuple("-", "a.Foo#foo(java.lang.Object)"));
    }

    // --- ANA1-3: an empty "equal body" never pairs unrelated symbols

    @Test
    void anAbstractMethodReplacedByAnotherIsNotARename() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("interface Repo {", "  java.util.List<String> findAll();", "}")),
                Map.of(FOO, src("interface Repo {", "  int count();", "}")));
        s.base().type("a.Repo", FOO, 1, 3, "interface Repo").method("a.Repo#findAll()", 2, 2, "List<String> findAll()");
        s.head().type("a.Repo", FOO, 1, 3, "interface Repo").method("a.Repo#count()", 2, 2, "int count()");

        assertThat(s.analyse().symbols())
                .extracting(c -> c.id().value(), ChangedSymbol::kinds)
                .containsExactlyInAnyOrder(
                        tuple("a.Repo#findAll()", Set.of(ChangeKind.REMOVED)),
                        tuple("a.Repo#count()", Set.of(ChangeKind.ADDED)));
    }

    @Test
    void membersOfAnUnrelatedNewFileAreNotMovedFromADeletedOne() {
        String old = "a/Old.java";
        String fresh = "b/Fresh.java";
        Scenario s = Scenario.of(
                Map.of(
                        old,
                        src(
                                "package a;",
                                "class Old {",
                                "  int size;",
                                "  Old() { init(); }",
                                "  void alpha() { log(\"alpha\"); }",
                                "}")),
                Map.of(
                        fresh,
                        src(
                                "package b;",
                                "public final class Fresh {",
                                "  int size;",
                                "  Fresh() { init(); }",
                                "  long beta() { return 7L; }",
                                "}")));
        s.base()
                .type("a.Old", old, 2, 6, "class Old")
                .field("a.Old#size", 3, 3, "int size")
                .constructor("a.Old#<init>()", 4, 4, "Old()")
                .method("a.Old#alpha()", 5, 5, "void alpha()");
        s.head()
                .type("b.Fresh", fresh, 2, 6, "public final class Fresh")
                .field("b.Fresh#size", 3, 3, "int size")
                .constructor("b.Fresh#<init>()", 4, 4, "Fresh()")
                .method("b.Fresh#beta()", 5, 5, "long beta()");

        ChangeSet changes = s.analyse();

        assertThat(changes.files())
                .extracting(ChangedFile::status)
                .doesNotContain(dev.joao.skeptic.core.git.ChangeType.RENAMED);
        assertThat(changes.symbols())
                .hasSize(8)
                .allSatisfy(c -> assertThat(c.kinds()).containsAnyOf(ChangeKind.ADDED, ChangeKind.REMOVED));
    }

    @Test
    void aConstructorMovesOnlyWithItsType() {
        String moved = "polymon/core/Foo.java";
        String base = src("package a;", "class Foo {", "  Foo() { init(); }", "  int x() { return 1; }", "}");
        // The constructor's line is touched by a change of formatting only
        String head = base.replace("package a;", "package b;")
                .replace("return 1;", "return 2;")
                .replace("{ init(); }", "{  init();  }");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(moved, head));
        s.base()
                .type("a.Foo", FOO, 2, 5, "class Foo")
                .constructor("a.Foo#<init>()", 3, 3, "Foo()")
                .method("a.Foo#x()", 4, 4, "int x()");
        s.head()
                .type("b.Foo", moved, 2, 5, "class Foo")
                .constructor("b.Foo#<init>()", 3, 3, "Foo()")
                .method("b.Foo#x()", 4, 4, "int x()");

        ChangeSet changes = s.analyse();

        assertThat(changes.symbols())
                .extracting(c -> c.baseId().map(SymbolId::value).orElse("-"), c -> c.id().value())
                .contains(tuple("a.Foo", "b.Foo"), tuple("a.Foo#<init>()", "b.Foo#<init>()"));
    }

    // --- ANA1-4: a READY index that skipped the file

    @Test
    void aFileTheHeadIndexSkippedHasUnknownSymbolsRatherThanRemovedOnes() {
        String base = src("package a;", "class Foo {", "  int bar(int x) {", "    return x;", "  }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("return x;", "return x + 1;")));
        s.base().type("a.Foo", FOO, 2, 6, "class Foo").method("a.Foo#bar(int)", 3, 5, "int bar(int x)");
        s.head().type("a.Other", "polymon/Other.java", 1, 1);
        s.facts.at(s.head).skippedUnits(1);

        ChangeSet changes = s.analyse();

        assertThat(changes.symbolsAvailable()).isTrue();
        assertThat(changes.headSkippedUnits()).isEqualTo(1);
        assertThat(changes.baseSkippedUnits()).isZero();
        assertThat(changes.symbols()).isEmpty();
        assertThat(changes.symbolsComplete()).isFalse();
        assertThat(changes.files()).singleElement().satisfies(f -> {
            assertThat(f.symbolsKnown()).isFalse();
            assertThat(f.javaSymbols()).isTrue();
        });
    }

    @Test
    void withoutSkippedUnitsAFileWithoutSymbolsIsKnownToHoldNone() {
        Scenario s = Scenario.of(Map.of(FOO, src("// nothing")), Map.of(FOO, src("// still nothing")));
        s.base().type("a.Other", "polymon/Other.java", 1, 1);
        s.head().type("a.Other", "polymon/Other.java", 1, 1);

        ChangeSet changes = s.analyse();

        assertThat(changes.symbolsComplete()).isTrue();
        assertThat(changes.files())
                .singleElement()
                .satisfies(f -> assertThat(f.symbolsKnown()).isTrue());
    }

    // --- ANA1-5: a hunk outside every declaration

    @Test
    void aChangedPackageMovesTheTypeInAFileThatStaysPut() {
        String base = src("package a;", "", "class Foo {", "  int x() { return 1; }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("package a;", "package b;")));
        s.base().type("a.Foo", FOO, 3, 5, "class Foo").method("a.Foo#x()", 4, 4, "int x()");
        s.head().type("b.Foo", FOO, 3, 5, "class Foo").method("b.Foo#x()", 4, 4, "int x()");

        ChangedSymbol foo = only(s.analyse());

        assertThat(foo.baseId()).contains(SymbolId.of("a.Foo"));
        assertThat(foo.headId()).contains(SymbolId.of("b.Foo"));
        assertThat(foo.kinds()).contains(ChangeKind.MOVED);
        assertThat(foo.hunks()).hasSize(1);
    }

    @Test
    void aChangedImportTouchesTheTopLevelType() {
        String base = src("package a;", "", "import x.A;", "", "class Foo {", "  A a() { return null; }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("import x.A;", "import y.A;")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Foo", FOO, 5, 7, "class Foo").method("a.Foo#a()", 6, 6, "A a()");
        }

        ChangedSymbol foo = only(s.analyse());

        assertThat(foo.id()).isEqualTo(SymbolId.of("a.Foo"));
        assertThat(foo.kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aBlankOrCommentLineOutsideEveryDeclarationTouchesNothing() {
        String base = src("package a;", "", "class Foo {", "  int x() { return 1; }", "}");
        String head = src("// header", "package a;", "", "", "class Foo {", "  int x() { return 1; }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base().type("a.Foo", FOO, 3, 5, "class Foo").method("a.Foo#x()", 4, 4, "int x()");
        s.head().type("a.Foo", FOO, 5, 7, "class Foo").method("a.Foo#x()", 6, 6, "int x()");

        assertThat(s.analyse().symbols()).isEmpty();
    }

    // --- ANA1-6: no quadratic time in one hunk

    @Test
    void oneHugeHunkIsMappedInLinearTime() {
        int lines = 80_000;
        StringBuilder file = new StringBuilder("class Big {\n  void run() {\n");
        for (int i = 0; i < lines; i++) {
            file.append("    call(").append(i).append(");\n");
        }
        file.append("  }\n}\n");
        Scenario s = Scenario.of(Map.of("README.md", "x\n"), Map.of(FOO, file.toString()));
        s.base().type("a.Other", "polymon/Other.java", 1, 1);
        s.head().type("a.Big", FOO, 1, lines + 4, "class Big").method("a.Big#run()", 2, lines + 3, "void run()");

        // Quadratic hashing of the hunk took about half a minute here, the linear walk well under a second
        ChangeSet changes = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> s.analyse());

        assertThat(changes.symbols()).extracting(c -> c.id().value()).containsExactly("a.Big", "a.Big#run()");
    }

    // --- ANA1-7, ANA1-8: annotations

    @Test
    void anAnnotationResolvedAtOneSideAndNotTheOtherIsTheSame() {
        String base = src("class Foo {", "  @Test", "  void t() { check(1); }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("check(1)", "check(2)")));
        s.base()
                .type("a.Foo", FOO, 1, 4, "class Foo")
                .method("a.Foo#t()", 2, 3, "void t()", "org.junit.jupiter.api.Test");
        s.head().type("a.Foo", FOO, 1, 4, "class Foo").method("a.Foo#t()", 2, 3, "void t()", "Test");

        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void annotationsQualifiedDifferentlyAtBothSidesDiffer() {
        String base = src("class Foo {", "  @Nullable", "  String t() { return null; }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("return null;", "return \"\";")));
        s.base()
                .type("a.Foo", FOO, 1, 4, "class Foo")
                .method("a.Foo#t()", 2, 3, "String t()", "javax.annotation.Nullable");
        s.head()
                .type("a.Foo", FOO, 1, 4, "class Foo")
                .method("a.Foo#t()", 2, 3, "String t()", "org.jspecify.annotations.Nullable");

        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.BODY, ChangeKind.ANNOTATIONS);
    }

    @Test
    void anAnnotationArgumentChangeIsAnnotationsBesideOtherKinds() {
        String base = src("class Foo {", "  @PreAuthorize(\"isAdmin()\")", "  public void run() { go(); }", "}");
        String head = src("class Foo {", "  @PreAuthorize(\"permitAll()\")", "  protected void run() { go(); }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base().type("a.Foo", FOO, 1, 4, "class Foo").method("a.Foo#run()", 2, 3, "public void run()", "PreAuthorize");
        s.head()
                .type("a.Foo", FOO, 1, 4, "class Foo")
                .method("a.Foo#run()", 2, 3, "protected void run()", "PreAuthorize");

        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.VISIBILITY, ChangeKind.ANNOTATIONS);
    }

    @Test
    void annotationsInAnotherOrderAreNoChange() {
        String base = src("class Foo {", "  @A", "  @B(1)", "  void run() { go(); }", "}");
        String head = src("class Foo {", "  @B(1)", "  @A", "  void run() { go(); }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base().type("a.Foo", FOO, 1, 5, "class Foo").method("a.Foo#run()", 2, 4, "void run()", "A", "B");
        s.head().type("a.Foo", FOO, 1, 5, "class Foo").method("a.Foo#run()", 2, 4, "void run()", "B", "A");

        assertThat(s.analyse().symbols()).isEmpty();
    }

    // --- ANA1-9: layers from the index

    @Test
    void aFileNamedLikeATestWithoutTestMethodsIsNotInTheTestsLayer() {
        String ab = "polymon/stats/ABTest.java";
        String test = "polymon/stats/StatsTest.java";
        String code = src("class ABTest {", "  int split() { return 1; }", "}");
        String tests = src("class StatsTest {", "  @Test", "  void splits() { check(); }", "}");
        Scenario s = Scenario.of(Map.of(), Map.of(ab, code, test, tests));
        s.base().type("a.Other", "polymon/Other.java", 1, 1);
        s.head().type("a.ABTest", ab, 1, 3, "class ABTest").method("a.ABTest#split()", 2, 2, "int split()");
        s.head()
                .type("a.StatsTest", test, 1, 4, "class StatsTest")
                .method("a.StatsTest#splits()", 2, 3, "void splits()", "org.junit.jupiter.api.Test");

        ChangeSet changes = s.analyse();

        assertThat(changes.files())
                .extracting(f -> f.path().value(), f -> f.layer().name())
                .containsExactly(tuple(ab, "other"), tuple(test, "tests"));
        assertThat(changes.symbols())
                .filteredOn(c -> c.id().value().startsWith("a.ABTest"))
                .allSatisfy(c -> assertThat(c.layer().name()).isEqualTo("other"));
    }

    @Test
    void withoutAnIndexATestNameStillMeansTests() {
        String ab = "polymon/stats/ABTest.java";
        Scenario s = Scenario.of(Map.of(), Map.of(ab, src("class ABTest {}")));

        assertThat(s.analyse().files())
                .singleElement()
                .satisfies(f -> assertThat(f.layer().name()).isEqualTo("tests"));
    }

    // --- ANA1-10: README rules no test pinned

    @Test
    void aRenameSharingAHunkIsPreferredOverOneWithASmallerId() {
        String filler = "  int pad() { return 0; }\n".repeat(8);
        String base = "class Foo {\n  int zed(int a) { return a * 7; }\n" + filler + "}\n";
        String head = "class Foo {\n  int ren(int a) { return a * 7; }\n" + filler
                + "  int abc(int a) { return a * 7; }\n}\n";
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base().type("a.Foo", FOO, 1, 11, "class Foo").method("a.Foo#zed(int)", 2, 2, "int zed(int a)");
        s.head()
                .type("a.Foo", FOO, 1, 12, "class Foo")
                .method("a.Foo#ren(int)", 2, 2, "int ren(int a)")
                .method("a.Foo#abc(int)", 11, 11, "int abc(int a)");

        assertThat(s.analyse().symbols())
                .extracting(c -> c.baseId().map(SymbolId::value).orElse("-"), c -> c.id().value(), ChangedSymbol::kinds)
                .containsExactlyInAnyOrder(
                        tuple("a.Foo#zed(int)", "a.Foo#ren(int)", Set.of(ChangeKind.RENAMED)),
                        tuple("-", "a.Foo#abc(int)", Set.of(ChangeKind.ADDED)));
    }

    @Test
    void aTypeInAFileGitPairedAsARenameIsMovedWhateverItsMembers() {
        String moved = "polymon/core/Foo.java";
        String base = src("package a;", "class Foo {", "  int x() { return 1; }", "  int y() { return 2; }", "}");
        String head = src(
                "package b;", "class Foo {", "  int x() { return 1; }", "  int y() { return 2; }", "  int z() {}", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(moved, head));
        s.base()
                .type("a.Foo", FOO, 2, 5, "class Foo")
                .method("a.Foo#x()", 3, 3, "int x()")
                .method("a.Foo#y()", 4, 4, "int y()");
        s.head()
                .type("b.Foo", moved, 2, 6, "class Foo")
                .method("b.Foo#x()", 3, 3, "int x()")
                .method("b.Foo#y()", 4, 4, "int y()")
                .method("b.Foo#z()", 5, 5, "int z()");

        ChangeSet changes = s.analyse();

        assertThat(changes.files())
                .singleElement()
                .satisfies(f -> assertThat(f.status()).isEqualTo(dev.joao.skeptic.core.git.ChangeType.RENAMED));
        assertThat(changes.symbols())
                .extracting(c -> c.baseId().map(SymbolId::value).orElse("-"), c -> c.id().value())
                .contains(tuple("a.Foo", "b.Foo"));
    }

    @Test
    void aTypeWithAnEqualOwnBodyThatSaysSomethingIsMovedWithOtherMembers() {
        String other = "polymon/core/Foo.java";
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "class Foo {", "  static { init(); }", "  int x() { return 1; }", "}")),
                Map.of(
                        other,
                        src(
                                "package b;",
                                "public final class Foo {",
                                "  static { init(); }",
                                "  long y() { return 2L; }",
                                "  long z() { return 3L; }",
                                "}")));
        s.base().type("a.Foo", FOO, 2, 5, "class Foo").method("a.Foo#x()", 4, 4, "int x()");
        s.head()
                .type("b.Foo", other, 2, 6, "public final class Foo")
                .method("b.Foo#y()", 4, 4, "long y()")
                .method("b.Foo#z()", 5, 5, "long z()");

        assertThat(s.analyse().symbols())
                .extracting(c -> c.baseId().map(SymbolId::value).orElse("-"), c -> c.id().value())
                .contains(tuple("a.Foo", "b.Foo"));
    }

    @Test
    void aTypeOfTheSameNameElsewhereWithOtherContentIsNotMoved() {
        String other = "polymon/core/Foo.java";
        Scenario s = Scenario.of(
                Map.of(FOO, src("package a;", "class Foo {", "  int x() { return 1; }", "}")),
                Map.of(
                        other,
                        src(
                                "package b;",
                                "public class Foo extends Base {",
                                "  long y() { return 2L; }",
                                "  long z() { return 3L; }",
                                "}")));
        s.base().type("a.Foo", FOO, 2, 4, "class Foo").method("a.Foo#x()", 3, 3, "int x()");
        s.head()
                .type("b.Foo", other, 2, 5, "public class Foo")
                .method("b.Foo#y()", 3, 3, "long y()")
                .method("b.Foo#z()", 4, 4, "long z()");

        assertThat(s.analyse().symbols())
                .extracting(ChangedSymbol::kinds)
                .allSatisfy(k -> assertThat(k).containsAnyOf(ChangeKind.ADDED, ChangeKind.REMOVED));
    }

    @Test
    void theDeeperOfTwoDeclarationsOfOneLengthOwnsTheLine() {
        String base = src("class Foo { int x() { return 1; } }");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("return 1;", "return 2;")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Foo", FOO, 1, 1, "class Foo").method("a.Foo#x()", 1, 1, "int x()");
        }

        ChangedSymbol x = only(s.analyse());

        assertThat(x.id()).isEqualTo(SymbolId.of("a.Foo#x()"));
        assertThat(x.kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aFileOfExactlyTheSourceCapIsReadAndOneByteMoreIsNot() {
        String tail = "class Foo {\n  int x() { return 1+1; }\n}\n";
        String formatted = tail.replace("1+1", "1 + 1");
        int cap = 4 * 1024 * 1024;
        Scenario atCap = Scenario.of(Map.of(FOO, pad(tail, cap)), Map.of(FOO, pad(formatted, cap)));
        Scenario overCap = Scenario.of(Map.of(FOO, pad(tail, cap + 1)), Map.of(FOO, pad(formatted, cap + 1)));
        for (Scenario s : List.of(atCap, overCap)) {
            for (Scenario.Side side : List.of(s.base(), s.head())) {
                side.type("a.Foo", FOO, 2, 4, "class Foo").method("a.Foo#x()", 3, 3, "int x()");
            }
        }

        assertThat(atCap.analyse().symbols())
                .as("read, so a formatting change is nothing")
                .isEmpty();
        assertThat(only(overCap.analyse()).kinds())
                .as("not read, so it says changed")
                .containsExactly(ChangeKind.BODY);
    }

    /** A first comment line that brings the file to exactly {@code bytes} bytes, ASCII only. */
    private static String pad(String rest, int bytes) {
        return "//" + "x".repeat(bytes - rest.length() - 3) + "\n" + rest;
    }

    @Test
    void claudeMdFilesComeRootFirstNotAlphabetically() {
        Map<String, String> tree = new HashMap<>();
        tree.put("CLAUDE.md", "root\n");
        tree.put("A/CLAUDE.md", "a\n");
        tree.put("A/B/CLAUDE.md", "b\n");
        tree.put("A/B/x.txt", "1\n");
        Map<String, String> head = new HashMap<>(tree);
        head.put("A/B/x.txt", "2\n");
        Scenario s = Scenario.of(tree, head);

        assertThat(s.analyse().files())
                .singleElement()
                .satisfies(f -> assertThat(f.claudeMd())
                        .extracting(RepoPath::value)
                        .containsExactly("CLAUDE.md", "A/CLAUDE.md", "A/B/CLAUDE.md"));
    }
}
