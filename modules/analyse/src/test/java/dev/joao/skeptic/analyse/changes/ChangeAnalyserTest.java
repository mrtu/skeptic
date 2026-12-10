package dev.joao.skeptic.analyse.changes;

import static dev.joao.skeptic.analyse.changes.Scenario.src;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ChangeAnalyserTest {
    private static final String FOO = "polymon/services/Foo.java";
    private static final String BAR = "a.Foo#bar(int)";
    private static final String BAZ = "a.Foo#baz()";

    /** The base file every scenario starts from. */
    private static final String BASE = src(
            "package a;",
            "",
            "public class Foo {",
            "    public int bar(int x) {",
            "        return x + 1;",
            "    }",
            "",
            "    public int baz() {",
            "        return 2;",
            "    }",
            "}");

    private static Scenario fooChange(String head) {
        Scenario s = Scenario.of(Map.of(FOO, BASE), Map.of(FOO, head));
        s.base()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");
        return s;
    }

    /** The head file with bar's lines replaced, bar spanning lines 4 to 6 and baz 8 to 10 as at the base. */
    private static String fooWithBar(String declaration, String body) {
        return src(
                "package a;",
                "",
                "public class Foo {",
                "    " + declaration + " {",
                "        " + body,
                "    }",
                "",
                "    public int baz() {",
                "        return 2;",
                "    }",
                "}");
    }

    private static ChangedSymbol only(ChangeSet changes) {
        assertThat(changes.symbols()).hasSize(1);
        return changes.symbols().getFirst();
    }

    @Test
    void aChangedStatementIsBody() {
        Scenario s = fooChange(fooWithBar("public int bar(int x)", "return x + 2;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        ChangedSymbol bar = only(s.analyse());

        assertThat(bar.baseId()).contains(SymbolId.of(BAR));
        assertThat(bar.headId()).contains(SymbolId.of(BAR));
        assertThat(bar.kinds()).containsExactly(ChangeKind.BODY);
        assertThat(bar.kind()).isEqualTo(SymbolKind.METHOD);
        assertThat(bar.layer().name()).isEqualTo("services");
        assertThat(bar.hunks()).hasSize(1);
        assertThat(bar.hunks().getFirst().path()).isEqualTo(RepoPath.of(FOO));
        assertThat(bar.baseLocation().orElseThrow().lines().start()).isEqualTo(4);
        assertThat(bar.headLocation().orElseThrow().lines().end()).isEqualTo(6);
    }

    @Test
    void aChangedModifierIsVisibility() {
        Scenario s = fooChange(fooWithBar("private int bar(int x)", "return x + 1;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "private int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.VISIBILITY);
    }

    @Test
    void anAddedAnnotationIsAnnotations() {
        Scenario s = fooChange(src(
                "package a;",
                "",
                "public class Foo {",
                "    @Deprecated",
                "    public int bar(int x) {",
                "        return x + 1;",
                "    }",
                "",
                "    public int baz() {",
                "        return 2;",
                "    }",
                "}"));
        s.head()
                .type("a.Foo", FOO, 3, 12)
                .method(BAR, 4, 7, "public int bar(int x)", "Deprecated")
                .method(BAZ, 9, 11, "public int baz()");

        ChangedSymbol bar = only(s.analyse());

        assertThat(bar.id()).isEqualTo(SymbolId.of(BAR));
        assertThat(bar.kinds()).containsExactly(ChangeKind.ANNOTATIONS);
    }

    @Test
    void anAnnotationArgumentChangeFallsBackToBody() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("class Foo {", "  @Timed(name = \"a(\")", "  int bar(int x) { return x; }", "}")),
                Map.of(FOO, src("class Foo {", "  @Timed(name = \"b(\")", "  int bar(int x) { return x; }", "}")));
        s.base().type("a.Foo", FOO, 1, 4).method(BAR, 2, 3, "int bar(int x)", "Timed");
        s.head().type("a.Foo", FOO, 1, 4).method(BAR, 2, 3, "int bar(int x)", "Timed");

        // The annotation's arguments changed: neither body nor signature, so the textual fallback says BODY
        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aNewReturnTypeIsSignature() {
        Scenario s = fooChange(fooWithBar("public long bar(int x)", "return x + 1;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public long bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.SIGNATURE);
    }

    @Test
    void anAddedThrowsClauseIsSignature() {
        Scenario s = fooChange(fooWithBar("public int bar(int x) throws java.io.IOException", "return x + 1;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.SIGNATURE);
    }

    @Test
    void aRenamedParameterIsNotASignatureChange() {
        Scenario s = fooChange(fooWithBar("public int bar(int y)", "return y + 1;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int y)")
                .method(BAZ, 8, 10, "public int baz()");

        assertThat(only(s.analyse()).kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void severalKindsAtOnce() {
        Scenario s = fooChange(src(
                "package a;",
                "",
                "public class Foo {",
                "    @Override",
                "    protected long bar(int x) {",
                "        return x * 2;",
                "    }",
                "",
                "    public int baz() {",
                "        return 2;",
                "    }",
                "}"));
        s.head()
                .type("a.Foo", FOO, 3, 12)
                .method(BAR, 4, 7, "protected long bar(int x)", "Override")
                .method(BAZ, 9, 11, "public int baz()");

        assertThat(only(s.analyse()).kinds())
                .containsExactly(ChangeKind.BODY, ChangeKind.SIGNATURE, ChangeKind.VISIBILITY, ChangeKind.ANNOTATIONS);
    }

    @Test
    void aParameterTypeChangeIsOneSignatureChange() {
        Scenario s = fooChange(fooWithBar("public int bar(long x)", "return (int) x + 1;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method("a.Foo#bar(long)", 4, 6, "public int bar(long x)")
                .method(BAZ, 8, 10, "public int baz()");

        ChangedSymbol bar = only(s.analyse());

        assertThat(bar.baseId()).contains(SymbolId.of(BAR));
        assertThat(bar.headId()).contains(SymbolId.of("a.Foo#bar(long)"));
        assertThat(bar.kinds()).containsExactly(ChangeKind.BODY, ChangeKind.SIGNATURE);
    }

    @Test
    void aParameterTypeChangeAloneIsOnlySignature() {
        Scenario s = fooChange(fooWithBar("public int bar(Integer x)", "return x + 1;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method("a.Foo#bar(java.lang.Integer)", 4, 6, "public int bar(Integer x)")
                .method(BAZ, 8, 10, "public int baz()");

        ChangedSymbol bar = only(s.analyse());

        assertThat(bar.headId()).contains(SymbolId.of("a.Foo#bar(java.lang.Integer)"));
        assertThat(bar.kinds()).containsExactly(ChangeKind.SIGNATURE);
    }

    @Test
    void aConstructorParameterChangeIsSignature() {
        String base = src("class Foo {", "  Foo(int x) {", "    this.x = x;", "  }", "}");
        String head = src("class Foo {", "  Foo(long x) {", "    this.x = x;", "  }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base().type("a.Foo", FOO, 1, 5).constructor("a.Foo#<init>(int)", 2, 4, "Foo(int x)");
        s.head().type("a.Foo", FOO, 1, 5).constructor("a.Foo#<init>(long)", 2, 4, "Foo(long x)");

        ChangedSymbol ctor = only(s.analyse());

        assertThat(ctor.kind()).isEqualTo(SymbolKind.CONSTRUCTOR);
        assertThat(ctor.baseId()).contains(SymbolId.of("a.Foo#<init>(int)"));
        assertThat(ctor.kinds()).containsExactly(ChangeKind.SIGNATURE);
    }

    @Test
    void aNewMethodIsAddedAndItsClassIsUntouched() {
        Scenario s = fooChange(src(
                "package a;",
                "",
                "public class Foo {",
                "    public int bar(int x) {",
                "        return x + 1;",
                "    }",
                "",
                "    public int qux() {",
                "        return 3;",
                "    }",
                "",
                "    public int baz() {",
                "        return 2;",
                "    }",
                "}"));
        s.head()
                .type("a.Foo", FOO, 3, 15)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method("a.Foo#qux()", 8, 10, "public int qux()")
                .method(BAZ, 12, 14, "public int baz()");

        ChangedSymbol qux = only(s.analyse());

        assertThat(qux.headId()).contains(SymbolId.of("a.Foo#qux()"));
        assertThat(qux.baseId()).isEmpty();
        assertThat(qux.kinds()).containsExactly(ChangeKind.ADDED);
        assertThat(qux.hunks()).isNotEmpty();
    }

    @Test
    void aDeletedMethodIsRemoved() {
        Scenario s = fooChange(src(
                "package a;",
                "",
                "public class Foo {",
                "    public int bar(int x) {",
                "        return x + 1;",
                "    }",
                "}"));
        s.head().type("a.Foo", FOO, 3, 7).method(BAR, 4, 6, "public int bar(int x)");

        ChangedSymbol baz = only(s.analyse());

        assertThat(baz.baseId()).contains(SymbolId.of(BAZ));
        assertThat(baz.headId()).isEmpty();
        assertThat(baz.kinds()).containsExactly(ChangeKind.REMOVED);
        assertThat(baz.layer().name()).isEqualTo("services");
    }

    @Test
    void aNewNameWithTheSameBodyIsRenamed() {
        Scenario s = fooChange(fooWithBar("public int inc(int x)", "return x + 1;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method("a.Foo#inc(int)", 4, 6, "public int inc(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        ChangedSymbol inc = only(s.analyse());

        assertThat(inc.baseId()).contains(SymbolId.of(BAR));
        assertThat(inc.headId()).contains(SymbolId.of("a.Foo#inc(int)"));
        assertThat(inc.kinds()).containsExactly(ChangeKind.RENAMED);
    }

    @Test
    void aNewNameWithAnotherBodyIsARemovalAndAnAddition() {
        Scenario s = fooChange(fooWithBar("public int inc(int x)", "return x + 5;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method("a.Foo#inc(int)", 4, 6, "public int inc(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        List<ChangedSymbol> symbols = s.analyse().symbols();

        assertThat(symbols)
                .extracting(ChangedSymbol::kinds)
                .containsExactlyInAnyOrder(Set.of(ChangeKind.REMOVED), Set.of(ChangeKind.ADDED));
    }

    @Test
    void aMethodUnderAnotherTypeWithAnEqualBodyIsMoved() {
        String bar = "polymon/services/Bar.java";
        Scenario s = Scenario.of(
                Map.of(FOO, BASE),
                Map.of(
                        FOO,
                        src(
                                "package a;",
                                "",
                                "public class Foo {",
                                "    public int bar(int x) {",
                                "        return x + 1;",
                                "    }",
                                "}"),
                        bar,
                        src(
                                "package a;",
                                "",
                                "public class Bar {",
                                "    public int baz() {",
                                "        return 2;",
                                "    }",
                                "}")));
        s.base()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");
        s.head().type("a.Foo", FOO, 3, 7).method(BAR, 4, 6, "public int bar(int x)");
        s.head().type("a.Bar", bar, 3, 7).method("a.Bar#baz()", 4, 6, "public int baz()");

        List<ChangedSymbol> symbols = s.analyse().symbols();

        assertThat(symbols).hasSize(2);
        ChangedSymbol type = symbols.get(0);
        assertThat(type.id()).isEqualTo(SymbolId.of("a.Bar"));
        assertThat(type.kinds()).containsExactly(ChangeKind.ADDED);
        ChangedSymbol baz = symbols.get(1);
        assertThat(baz.baseId()).contains(SymbolId.of(BAZ));
        assertThat(baz.headId()).contains(SymbolId.of("a.Bar#baz()"));
        assertThat(baz.basePath()).contains(RepoPath.of(FOO));
        assertThat(baz.headPath()).contains(RepoPath.of(bar));
        assertThat(baz.kinds()).containsExactly(ChangeKind.MOVED);
        assertThat(baz.hunks()).extracting(FileHunk::path).containsExactly(RepoPath.of(bar), RepoPath.of(FOO));
    }

    @Test
    void aRenamedFileWithAnUnchangedClassIsMoved() {
        String moved = "polymon/core/Foo.java";
        Scenario s = Scenario.of(Map.of(FOO, BASE), Map.of(moved, BASE));
        s.base()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");
        s.head()
                .type("a.Foo", moved, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        ChangeSet changes = s.analyse();

        assertThat(changes.files()).singleElement().satisfies(f -> {
            assertThat(f.status()).isEqualTo(ChangeType.RENAMED);
            assertThat(f.basePath()).contains(RepoPath.of(FOO));
            assertThat(f.layer().name()).isEqualTo("other");
        });
        ChangedSymbol foo = only(changes);
        assertThat(foo.id()).isEqualTo(SymbolId.of("a.Foo"));
        assertThat(foo.kind()).isEqualTo(SymbolKind.CLASS);
        assertThat(foo.kinds()).containsExactly(ChangeKind.MOVED);
        assertThat(foo.hunks()).isEmpty();
        assertThat(foo.layer().name()).isEqualTo("other");
    }

    @Test
    void aClassMovedToAnotherPackageWithItsFileIsMoved() {
        String moved = "polymon/core/Foo.java";
        String head = BASE.replace("package a;", "package b;");
        Scenario s = Scenario.of(Map.of(FOO, BASE), Map.of(moved, head));
        s.base()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");
        s.head()
                .type("b.Foo", moved, 3, 11)
                .method("b.Foo#bar(int)", 4, 6, "public int bar(int x)")
                .method("b.Foo#baz()", 8, 10, "public int baz()");

        ChangedSymbol foo = only(s.analyse());

        assertThat(foo.baseId()).contains(SymbolId.of("a.Foo"));
        assertThat(foo.headId()).contains(SymbolId.of("b.Foo"));
        assertThat(foo.kinds()).containsExactly(ChangeKind.MOVED);
    }

    @Test
    void aLambdaInsertedInAMethodIsBodyOfTheMethod() {
        Scenario s = fooChange(src(
                "package a;",
                "",
                "public class Foo {",
                "    public int bar(int x) {",
                "        Runnable r = () -> {",
                "            System.out.println(x);",
                "        };",
                "        return x + 1;",
                "    }",
                "",
                "    public int baz() {",
                "        return 2;",
                "    }",
                "}"));
        s.head()
                .type("a.Foo", FOO, 3, 14)
                .method(BAR, 4, 9, "public int bar(int x)")
                .lambda(BAR + "$lambda1", 5, 7)
                .method(BAZ, 11, 13, "public int baz()");

        ChangedSymbol bar = only(s.analyse());

        assertThat(bar.id()).isEqualTo(SymbolId.of(BAR));
        assertThat(bar.kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aChangeInsideAnAnonymousClassIsBodyOfTheEnclosingMethod() {
        String base = src(
                "class Foo {",
                "  Runnable bar(int x) {",
                "    return new Runnable() {",
                "      public void run() {",
                "        System.out.println(x);",
                "      }",
                "    };",
                "  }",
                "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, base.replace("println(x)", "println(x + 1)")));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Foo", FOO, 1, 9)
                    .method("a.Foo#bar(int)", 2, 8, "Runnable bar(int x)")
                    .anonymous("a.Foo$1", 3, 7)
                    .method("a.Foo$1#run()", 4, 6, "public void run()");
        }

        ChangedSymbol bar = only(s.analyse());

        assertThat(bar.id()).isEqualTo(SymbolId.of(BAR));
        assertThat(bar.kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aLambdaRemovedFromAMethodIsBodyOfTheMethod() {
        String base =
                src("class Foo {", "  int bar(int x) {", "    Runnable r = () -> {};", "    return x;", "  }", "}");
        String head = src("class Foo {", "  int bar(int x) {", "    return x;", "  }", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base().type("a.Foo", FOO, 1, 6).method(BAR, 2, 5, "int bar(int x)").lambda(BAR + "$lambda1", 3, 3);
        s.head().type("a.Foo", FOO, 1, 5).method(BAR, 2, 4, "int bar(int x)");

        ChangedSymbol bar = only(s.analyse());

        assertThat(bar.id()).isEqualTo(SymbolId.of(BAR));
        assertThat(bar.kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void anOverloadAddedBesideAnUnchangedOneIsAddedAlone() {
        Scenario s = fooChange(src(
                "package a;",
                "",
                "public class Foo {",
                "    public int bar(int x) {",
                "        return x + 1;",
                "    }",
                "",
                "    public int bar(long x) {",
                "        return (int) x + 1;",
                "    }",
                "",
                "    public int baz() {",
                "        return 2;",
                "    }",
                "}"));
        s.head()
                .type("a.Foo", FOO, 3, 15)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method("a.Foo#bar(long)", 8, 10, "public int bar(long x)")
                .method(BAZ, 12, 14, "public int baz()");

        ChangedSymbol overload = only(s.analyse());

        assertThat(overload.headId()).contains(SymbolId.of("a.Foo#bar(long)"));
        assertThat(overload.kinds()).containsExactly(ChangeKind.ADDED);
    }

    @Test
    void aFieldTypeChangeIsSignatureAndAnInitialiserChangeIsBody() {
        String base = src("class Foo {", "  private int count = 0;", "  private String name = \"a\";", "}");
        String head = src("class Foo {", "  private long count = 0;", "  private String name = \"b\";", "}");
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base()
                .type("a.Foo", FOO, 1, 4)
                .field("a.Foo#count", 2, 2, "private int count")
                .field("a.Foo#name", 3, 3, "private String name");
        s.head()
                .type("a.Foo", FOO, 1, 4)
                .field("a.Foo#count", 2, 2, "private long count")
                .field("a.Foo#name", 3, 3, "private String name");

        List<ChangedSymbol> symbols = s.analyse().symbols();

        assertThat(symbols)
                .extracting(ChangedSymbol::id)
                .containsExactly(SymbolId.of("a.Foo#count"), SymbolId.of("a.Foo#name"));
        assertThat(symbols.get(0).kinds()).containsExactly(ChangeKind.SIGNATURE);
        assertThat(symbols.get(1).kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aNewSuperclassIsASignatureChangeOfTheType() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("class Foo {", "  int x;", "}")),
                Map.of(FOO, src("class Foo extends Base {", "  int x;", "}")));
        s.base().type("a.Foo", FOO, 1, 3, "class Foo").field("a.Foo#x", 2, 2, "int x");
        s.head().type("a.Foo", FOO, 1, 3, "class Foo").field("a.Foo#x", 2, 2, "int x");

        ChangedSymbol foo = only(s.analyse());

        assertThat(foo.id()).isEqualTo(SymbolId.of("a.Foo"));
        assertThat(foo.kinds()).containsExactly(ChangeKind.SIGNATURE);
    }

    @Test
    void lineOutsideAnyMemberBelongsToTheType() {
        Scenario s = Scenario.of(
                Map.of(FOO, src("class Foo {", "  static { init(); }", "  int x;", "}")),
                Map.of(FOO, src("class Foo {", "  static { init(2); }", "  int x;", "}")));
        s.base().type("a.Foo", FOO, 1, 4, "class Foo").field("a.Foo#x", 3, 3, "int x");
        s.head().type("a.Foo", FOO, 1, 4, "class Foo").field("a.Foo#x", 3, 3, "int x");

        ChangedSymbol foo = only(s.analyse());

        assertThat(foo.id()).isEqualTo(SymbolId.of("a.Foo"));
        assertThat(foo.kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aCommentOnlyChangeIsBodyAndAFormattingChangeIsNothing() {
        Scenario comment = fooChange(fooWithBar("public int bar(int x)", "return x + 1; // one more"));
        comment.head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");
        assertThat(only(comment.analyse()).kinds()).containsExactly(ChangeKind.BODY);

        Scenario formatting = fooChange(fooWithBar("public int bar(int x)", "return x  +  1 ;"));
        formatting
                .head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");
        assertThat(formatting.analyse().symbols()).isEmpty();
    }

    @Test
    void aStringLiteralKeepsItsSpaces() {
        Scenario t = Scenario.of(
                Map.of(FOO, fooWithBar("public int bar(int x)", "return (\"a  b\" + x).length();")),
                Map.of(FOO, fooWithBar("public int bar(int x)", "return (\"a b\" + x).length();")));
        for (Scenario.Side side : List.of(t.base(), t.head())) {
            side.type("a.Foo", FOO, 3, 11)
                    .method(BAR, 4, 6, "public int bar(int x)")
                    .method(BAZ, 8, 10, "public int baz()");
        }

        assertThat(only(t.analyse()).kinds()).containsExactly(ChangeKind.BODY);
    }

    @Test
    void aDeletedFileRemovesItsTypeAndMembers() {
        Scenario s = Scenario.of(Map.of(FOO, BASE, "README.md", "x\n"), Map.of("README.md", "x\n"));
        s.base()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");
        s.head().type("a.Other", "polymon/Other.java", 1, 1);

        ChangeSet changes = s.analyse();

        assertThat(changes.symbols())
                .extracting(ChangedSymbol::id)
                .containsExactly(SymbolId.of("a.Foo"), SymbolId.of(BAR), SymbolId.of(BAZ));
        assertThat(changes.symbols()).allSatisfy(c -> assertThat(c.kinds()).containsExactly(ChangeKind.REMOVED));
        assertThat(changes.files()).singleElement().satisfies(f -> {
            assertThat(f.status()).isEqualTo(ChangeType.DELETED);
            assertThat(f.javaSymbols()).isTrue();
            assertThat(f.basePath()).contains(RepoPath.of(FOO));
        });
    }

    @Test
    void aHeadThatIsNotIndexedListsFilesWithTheirLayersOnly() {
        Scenario s = Scenario.of(
                Map.of(FOO, BASE, "polymon/BUILD", "x\n"),
                Map.of(FOO, fooWithBar("public int bar(int x)", "return x + 2;"), "polymon/BUILD", "y\n"));
        s.base()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        ChangeSet changes = s.analyse();

        assertThat(changes.symbolsAvailable()).isFalse();
        assertThat(changes.baseIndex()).isEqualTo(IndexAvailability.READY);
        assertThat(changes.headIndex()).isEqualTo(IndexAvailability.NOT_INDEXED);
        assertThat(changes.symbols()).isEmpty();
        assertThat(changes.files())
                .extracting(f -> f.path().value(), f -> f.layer().name(), ChangedFile::javaSymbols)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("polymon/BUILD", "build", false),
                        org.assertj.core.groups.Tuple.tuple(FOO, "services", true));
    }

    @Test
    void aBaseThatIsNotIndexedListsNoSymbols() {
        Scenario unindexed =
                Scenario.of(Map.of(FOO, BASE), Map.of(FOO, fooWithBar("public int bar(int x)", "return 0;")));
        unindexed.head().type("a.Foo", FOO, 3, 11).method(BAR, 4, 6, "public int bar(int x)");

        ChangeSet changes = unindexed.analyse();

        assertThat(changes.baseIndex()).isEqualTo(IndexAvailability.NOT_INDEXED);
        assertThat(changes.headIndex()).isEqualTo(IndexAvailability.READY);
        assertThat(changes.symbols()).isEmpty();
        assertThat(changes.files())
                .singleElement()
                .satisfies(f -> assertThat(f.javaSymbols()).isTrue());
    }

    @Test
    void aJavaFileTheIndexHasNoSymbolsForHoldsNone() {
        Scenario s = Scenario.of(
                Map.of(FOO, BASE, "polymon/Empty.java", "// nothing\n"),
                Map.of(FOO, BASE, "polymon/Empty.java", "// still nothing\n"));
        s.base().type("a.Foo", FOO, 3, 11);
        s.head().type("a.Foo", FOO, 3, 11);

        ChangeSet changes = s.analyse();

        assertThat(changes.symbolsAvailable()).isTrue();
        assertThat(changes.symbols()).isEmpty();
        assertThat(changes.files())
                .singleElement()
                .satisfies(f -> assertThat(f.javaSymbols()).isFalse());
    }

    @Test
    void filesAndSymbolsComeInADeterministicOrder() {
        String zed = "polymon/zed/Zed.java";
        String head = fooWithBar("public int bar(int x)", "return x + 2;").replace("return 2;", "return 3;");
        Scenario s = Scenario.of(
                Map.of(zed, src("class Zed {", "  int z() { return 1; }", "}"), FOO, BASE, "docs/a.md", "a\n"),
                Map.of(zed, src("class Zed {", "  int z() { return 2; }", "}"), FOO, head, "docs/a.md", "b\n"));
        for (Scenario.Side side : List.of(s.base(), s.head())) {
            side.type("a.Zed", zed, 1, 3).method("a.Zed#z()", 2, 2, "int z()");
            side.type("a.Foo", FOO, 3, 11)
                    .method(BAR, 4, 6, "public int bar(int x)")
                    .method(BAZ, 8, 10, "public int baz()");
        }

        ChangeSet first = s.analyse();

        assertThat(first.files()).extracting(f -> f.path().value()).containsExactly("docs/a.md", FOO, zed);
        assertThat(first.symbols())
                .extracting(ChangedSymbol::id)
                .containsExactly(SymbolId.of(BAR), SymbolId.of(BAZ), SymbolId.of("a.Zed#z()"));
        assertThat(s.analyse()).isEqualTo(first);
    }

    @Test
    void filesCarryTheirClaudeMdFilesAndSkillReferences() {
        Map<String, String> tree = Map.of(
                "CLAUDE.md", "root\n",
                "polymon/CLAUDE.md", "polymon\n",
                "firewatch/CLAUDE.md", "firewatch\n",
                "polymon/handlers/graphql/Api.graphqls", "type Query\n");
        Map<String, String> headTree = new java.util.HashMap<>(tree);
        headTree.put("polymon/handlers/graphql/Api.graphqls", "type Query { a: Int }\n");
        headTree.put("polymon/handlers/CLAUDE.md", "only at the head\n");
        headTree.put("tools/run.sh", "echo\n");
        Scenario s = Scenario.of(tree, headTree);

        ChangeSet changes = s.analyse();

        ChangedFile schema = changes.files().stream()
                .filter(f -> f.path().value().endsWith(".graphqls"))
                .findFirst()
                .orElseThrow();
        assertThat(schema.claudeMd()).extracting(RepoPath::value).containsExactly("CLAUDE.md", "polymon/CLAUDE.md");
        assertThat(schema.skillReferences()).containsExactly("backend-polymon.md");
        assertThat(schema.layer().name()).isEqualTo("graphql");
        assertThat(schema.javaSymbols()).isFalse();
        ChangedFile script = changes.files().stream()
                .filter(f -> f.path().value().equals("tools/run.sh"))
                .findFirst()
                .orElseThrow();
        assertThat(script.claudeMd()).extracting(RepoPath::value).containsExactly("CLAUDE.md");
        assertThat(script.skillReferences()).isEmpty();
        assertThat(script.status()).isEqualTo(ChangeType.ADDED);
        assertThat(script.basePath()).isEmpty();
    }

    @Test
    void theScopeMustBeTheDiffsHead() {
        Scenario s = fooChange(BASE);
        ReviewScope other = new ReviewScope(s.scope().job(), s.scope().pr(), s.head, s.base, Set.of());

        assertThatThrownBy(() -> new ChangeAnalyser().analyse(other, s.diff(), s.facts, s.git))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void customRulesGiveTheLayers() {
        LayerRules rules = LayerRules.parse("""
                {"layers": [{"name": "all", "weight": 9, "paths": ["**"]}],
                 "fallback": {"name": "none", "weight": 0},
                 "references": []}
                """);
        Scenario s = fooChange(fooWithBar("public int bar(int x)", "return x + 2;"));
        s.head()
                .type("a.Foo", FOO, 3, 11)
                .method(BAR, 4, 6, "public int bar(int x)")
                .method(BAZ, 8, 10, "public int baz()");

        ChangeSet changes = new ChangeAnalyser(rules).analyse(s.scope(), s.diff(), s.facts, s.git);

        assertThat(only(changes).layer()).isEqualTo(new Layer("all", 9, false, false));
        assertThat(changes.files().getFirst().layer().name()).isEqualTo("all");
        assertThat(changes.base()).isEqualTo(s.base);
        assertThat(changes.head()).isEqualTo(s.head);
    }

    @Test
    void aSameNamedMemberInAnotherHunkIsNotASignatureChange() {
        String filler = "        int a = 0;\n".repeat(10);
        String base = "class Foo {\n    int bar(int x) {\n" + filler + "        return x;\n    }\n"
                + "    int baz() {\n" + filler + "        return 0;\n    }\n}\n";
        String head = "class Foo {\n    int qux() {\n" + filler + "        return x;\n    }\n"
                + "    int baz() {\n" + filler + "        return 0;\n    }\n"
                + "    int bar(long x) {\n        return 1;\n    }\n}\n";
        Scenario s = Scenario.of(Map.of(FOO, base), Map.of(FOO, head));
        s.base().type("a.Foo", FOO, 1, 28).method(BAR, 2, 13, "int bar(int x)").method(BAZ, 14, 27, "int baz()");
        s.head()
                .type("a.Foo", FOO, 1, 31)
                .method("a.Foo#qux()", 2, 13, "int qux()")
                .method(BAZ, 14, 27, "int baz()")
                .method("a.Foo#bar(long)", 28, 30, "int bar(long x)");

        List<ChangedSymbol> symbols = s.analyse().symbols();

        assertThat(symbols)
                .extracting(c -> c.id().value(), ChangedSymbol::kinds)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(BAR, Set.of(ChangeKind.REMOVED)),
                        org.assertj.core.groups.Tuple.tuple("a.Foo#qux()", Set.of(ChangeKind.ADDED)),
                        org.assertj.core.groups.Tuple.tuple("a.Foo#bar(long)", Set.of(ChangeKind.ADDED)));
    }

    @Test
    void aFileTooBigToReadIsComparedByTheIndexAlone() {
        String big = "// " + "x".repeat(5 * 1024 * 1024) + "\n";
        String base = big + src("class Foo {", "  public int bar(int x) { return x; }", "}");
        String body = big + src("class Foo {", "  public int bar(int x) { return x + 1; }", "}");
        String visibility = big + src("class Foo {", "  private int bar(int x) { return x; }", "}");

        Scenario bodyChange = Scenario.of(Map.of(FOO, base), Map.of(FOO, body));
        bodyChange.base().type("a.Foo", FOO, 2, 4).method(BAR, 3, 3, "public int bar(int x)");
        bodyChange.head().type("a.Foo", FOO, 2, 4).method(BAR, 3, 3, "public int bar(int x)");
        assertThat(only(bodyChange.analyse()).kinds()).containsExactly(ChangeKind.BODY);

        Scenario visibilityChange = Scenario.of(Map.of(FOO, base), Map.of(FOO, visibility));
        visibilityChange.base().type("a.Foo", FOO, 2, 4).method(BAR, 3, 3, "public int bar(int x)");
        visibilityChange.head().type("a.Foo", FOO, 2, 4).method(BAR, 3, 3, "private int bar(int x)");
        assertThat(only(visibilityChange.analyse()).kinds()).containsExactly(ChangeKind.VISIBILITY);
    }
}
