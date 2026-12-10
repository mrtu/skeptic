package dev.joao.skeptic.analyse.internal.changes;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.changes.Declarations.Declaration;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DeclarationsTest {
    private static SymbolFact fact(SymbolKind kind, String id, String name, String signature) {
        return new SymbolFact(
                SymbolId.of(id),
                kind,
                name,
                signature,
                Optional.empty(),
                new SourceLocation(RepoPath.of("A.java"), LineRange.of(1, 1)),
                new NamePosition(1, 1, 2),
                Optional.empty(),
                Set.of(),
                List.of());
    }

    @Test
    void normaliseSqueezesWhitespaceAndDropsComments() {
        assertThat(Declarations.normalise("int  x =\n\t 1 ; // one\n", false)).isEqualTo("int x=1;");
        assertThat(Declarations.normalise("a /* b */ c", false)).isEqualTo("a c");
        assertThat(Declarations.normalise("a/* b */+c", false)).isEqualTo("a+c");
        assertThat(Declarations.normalise("a // b", true)).isEqualTo("a//b");
        assertThat(Declarations.normalise("x /* unclosed", false)).isEqualTo("x");
        assertThat(Declarations.normalise("x // no newline", false)).isEqualTo("x");
        assertThat(Declarations.normalise("  lead", false)).isEqualTo("lead");
    }

    @Test
    void normaliseKeepsLiteralsWhole() {
        assertThat(Declarations.normalise("s = \"a  // b\" ;", false)).isEqualTo("s=\"a  // b\";");
        assertThat(Declarations.normalise("s = \"a \\\"  b\";", false)).isEqualTo("s=\"a \\\"  b\";");
        assertThat(Declarations.normalise("c = '/' ;", false)).isEqualTo("c='/';");
        assertThat(Declarations.normalise("t = \"\"\"\n  a  b\n\"\"\";", false)).isEqualTo("t=\"\"\"\n  a  b\n\"\"\";");
        assertThat(Declarations.normalise("u = \"open\nx  y", false)).isEqualTo("u=\"open\nx y");
    }

    @Test
    void aMethodSplitsIntoThrowsAndBody() {
        SymbolFact bar = fact(SymbolKind.METHOD, "a.Foo#bar(int)", "bar", "public int bar(int x)");

        Declaration d = Declarations.of(
                bar,
                "/** Doc. */\n@Timed(name = \"bar(\")\n@Override\npublic int bar(int x) throws IOException {\n"
                        + "  return x;\n}\n");

        assertThat(d.tail()).isEqualTo("throws IOException");
        assertThat(d.body()).isEqualTo("{return x;}");
        assertThat(d.raw()).startsWith("/**Doc.*/@Timed");
    }

    @Test
    void anAbstractMethodHasNoBody() {
        SymbolFact bar = fact(SymbolKind.METHOD, "a.Foo#bar()", "bar", "abstract int bar()");

        Declaration d = Declarations.of(bar, "abstract int bar() throws E;");

        assertThat(d.tail()).isEqualTo("throws E");
        assertThat(d.body()).isEmpty();
    }

    @Test
    void aConstructorIsFoundByItsTypeName() {
        SymbolFact ctor = fact(SymbolKind.CONSTRUCTOR, "a.Outer$Foo#<init>(int)", "<init>", "Foo(int x)");

        Declaration d = Declarations.of(ctor, "Foo(int x) { this.x = x; }");

        assertThat(d.tail()).isEmpty();
        assertThat(d.body()).isEqualTo("{this.x=x;}");
    }

    @Test
    void aFieldsBodyIsItsInitialiser() {
        SymbolFact count = fact(SymbolKind.FIELD, "a.Foo#count", "count", "private int count");

        assertThat(Declarations.of(count, "private int count = compute(1);").body())
                .isEqualTo("=compute(1);");
        assertThat(Declarations.of(count, "private int count;").body()).isEmpty();
        assertThat(Declarations.of(count, "private int count, other = 2;").body())
                .isEmpty();
        assertThat(Declarations.of(count, "private Count count = new Count();").body())
                .isEqualTo("=new Count();");
    }

    @Test
    void aTypesTailIsWhatFollowsItsName() {
        SymbolFact foo = fact(SymbolKind.CLASS, "a.Foo", "Foo", "public class Foo<T>");

        Declaration d = Declarations.of(foo, "@Value.Immutable\npublic class Foo<T> extends Bar implements Baz {\n}\n");

        assertThat(d.tail()).isEqualTo("<T>extends Bar implements Baz");
        assertThat(d.body()).isEqualTo("{}");
        SymbolFact record = fact(SymbolKind.RECORD, "a.P", "P", "record P");
        assertThat(Declarations.of(record, "record P(int a) {}").tail()).isEqualTo("(int a)");
        assertThat(Declarations.of(record, "record P(int a);").body()).isEmpty();
    }

    @Test
    void whatCannotBeSplitIsAllBody() {
        SymbolFact bar = fact(SymbolKind.METHOD, "a.Foo#bar()", "bar", "int bar()");
        assertThat(Declarations.of(bar, "int other() {}"))
                .isEqualTo(new Declaration("int other(){}", "", "int other(){}"));
        assertThat(Declarations.of(bar, "int bar( {")).isEqualTo(new Declaration("int bar({", "", "int bar({"));
        SymbolFact field = fact(SymbolKind.FIELD, "a.Foo#f", "f", "int f");
        assertThat(Declarations.of(field, "int g;").body()).isEqualTo("int g;");
        SymbolFact type = fact(SymbolKind.CLASS, "a.Foo", "Foo", "class Foo");
        assertThat(Declarations.of(type, "class Bar {}").body()).isEqualTo("class Bar{}");
        Declaration unclosed = Declarations.of(type, "@Ann(x = \"y\" class Foo {}");
        assertThat(unclosed.tail()).isEmpty();
        assertThat(unclosed.body()).isEqualTo(unclosed.raw());
    }

    @Test
    void doubledPlusAndMinusKeepTheirSpace() {
        assertThat(Declarations.normalise("x + ++y", false)).isNotEqualTo(Declarations.normalise("x++ + y", false));
        assertThat(Declarations.normalise("a - -b", false)).isEqualTo("a- -b");
        assertThat(Declarations.normalise("a + -b", false)).isEqualTo("a+-b");
        assertThat(Declarations.normalise("a  +  b", false)).isEqualTo("a+b");
    }

    @Test
    void aFieldSharingItsDeclarationEndsAtTheNextComma() {
        SymbolFact a = fact(SymbolKind.FIELD, "a.Foo#a", "a", "int a");
        String source = "int a = f(1, 2), b = new int[] {3, 4};";

        assertThat(Declarations.of(a, source, true).body()).isEqualTo("=f(1,2)");
        assertThat(Declarations.of(a, source, false).body()).isEqualTo("=f(1,2),b=new int[]{3,4};");
        SymbolFact b = fact(SymbolKind.FIELD, "a.Foo#b", "b", "int[] b");
        assertThat(Declarations.of(b, source, true).body()).isEqualTo("=new int[]{3,4}");
        assertThat(Declarations.of(b, "int a, b;", true).body()).isEmpty();
    }

    @Test
    void anEnumConstantsBodyIsItsArgumentsAndClassBody() {
        SymbolFact on = fact(SymbolKind.FIELD, "a.Mode#ON", "ON", "ON");
        SymbolFact off = fact(SymbolKind.FIELD, "a.Mode#OFF", "OFF", "OFF");
        String source = "ON(\"a, b\", 1), OFF { int x() { return 2; } };";

        assertThat(Declarations.of(on, source, true).body()).isEqualTo("(\"a, b\",1)");
        assertThat(Declarations.of(off, source, true).body()).isEqualTo("{int x(){return 2;}}");
        assertThat(Declarations.of(on, "ON, OFF;", true).body()).isEmpty();
    }

    @Test
    void leadingAnnotationsAreKeptApartWithSimpleNamesAndSorted() {
        SymbolFact run = fact(SymbolKind.METHOD, "a.Foo#run()", "run", "void run()");

        Declaration d = Declarations.of(
                run,
                "/** Doc. */\n// note\n@org.x.Timed( name = \"a\" )\n@Deprecated\n@ unusual\nvoid run() { go(); }\n");

        assertThat(d.annotations()).containsExactly("@", "@Deprecated", "@Timed(name=\"a\")");
        assertThat(d.rawWithoutAnnotations()).isEqualTo("/**Doc.*///note unusual void run(){go();}");
        assertThat(Declarations.of(run, "@Bad(unclosed void run() {}").annotations())
                .isEmpty();
        assertThat(Declarations.of(run, "void run() {}").annotations()).isEmpty();
    }

    @Test
    void aBodyIsInformativeWhenItHoldsMoreThanBracesAndSemicolons() {
        assertThat(new Declaration("", "", "").informativeBody()).isFalse();
        assertThat(new Declaration("", "", "{}").informativeBody()).isFalse();
        assertThat(new Declaration("", "", "{ ; }").informativeBody()).isFalse();
        assertThat(new Declaration("", "", "{x();}").informativeBody()).isTrue();
        assertThat(new Declaration("", "", "=1").informativeBody()).isTrue();
    }

    @Test
    void theShapeLeavesOutModifiersAndNames() {
        assertThat(Declarations.shape(fact(
                        SymbolKind.METHOD,
                        "a.F#m(java.util.Map,int)",
                        "m",
                        "public static <T> Map<K, V> m(Map<K, V> map, int n)")))
                .isEqualTo("<T> Map<K, V>(Map<K, V>,int)");
        assertThat(Declarations.shape(fact(SymbolKind.METHOD, "a.F#m()", "m", "void m()")))
                .isEqualTo("void()");
        assertThat(Declarations.shape(fact(SymbolKind.CONSTRUCTOR, "a.F#<init>(int)", "<init>", "protected F(int x)")))
                .isEqualTo("(int)");
        assertThat(Declarations.shape(fact(SymbolKind.METHOD, "a.F#m()", "m", "odd")))
                .isEqualTo("odd");
        assertThat(Declarations.shape(fact(SymbolKind.FIELD, "a.F#f", "f", "private final List<String> f")))
                .isEqualTo("List<String>");
        assertThat(Declarations.shape(fact(SymbolKind.CLASS, "a.F", "F", "public final class F<T>")))
                .isEqualTo("class <T>");
        assertThat(Declarations.shape(fact(SymbolKind.INTERFACE, "a.F", "F", "public interface F")))
                .isEqualTo("interface");
    }
}
