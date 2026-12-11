package dev.joao.skeptic.analyse.internal.signals;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.signals.SignalRules;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The lexer, quoting, loop scan, catch clauses, signature parameters and config key readers the detectors share. */
class LexicalHelpersTest {
    @Test
    void codeBlanksCommentsAndLiteralContentsButKeepsLines() {
        String src =
                "int a = 1; // x(\n/* y { */ String s = \"}{\\\"\"; char c = '\\'';\nString t = \"\"\"\n  ){\n  \"\"\";";
        JavaText t = JavaText.of(src);

        assertThat(t.code(0, t.length()))
                .isEqualTo("int a = 1;" + " ".repeat(6) + "\n"
                        + " ".repeat(9) + " String s = \"    \"; char c = '  ';\n"
                        + "String t = \"\"\"\n"
                        + "    \n"
                        + "  \"\"\";");
        assertThat(t.lines()).isEqualTo(5);
        assertThat(t.commentOn(1)).isEqualTo("// x(");
        assertThat(t.commentOn(2)).isEqualTo("/* y { */");
        assertThat(t.inComment(src.indexOf("y {"))).isTrue();
        assertThat(t.inComment(src.indexOf("String s"))).isFalse();
    }

    @Test
    void bracketsMatchAcrossLinesAndIgnoreLiterals() {
        String src = "void f() {\n  g(\")\", h[1]);\n}";
        JavaText t = JavaText.of(src);

        assertThat(t.matching(src.indexOf('{'))).isEqualTo(src.lastIndexOf('}'));
        assertThat(t.matching(src.indexOf("g(") + 1)).isEqualTo(src.indexOf(");"));
        assertThat(t.matching(src.indexOf('['))).isEqualTo(src.indexOf(']'));
        assertThat(t.matching(0)).isEqualTo(-1);
        assertThat(JavaText.of("f(}").matching(1)).isEqualTo(-1);
    }

    @Test
    void linesAndOffsetsRoundTrip() {
        JavaText t = JavaText.of("ab\ncd\n\nef");

        assertThat(t.lineOf(0)).isEqualTo(1);
        assertThat(t.lineOf(3)).isEqualTo(2);
        assertThat(t.lineOf(4)).isEqualTo(2);
        assertThat(t.lineOf(6)).isEqualTo(3);
        assertThat(t.offset(2, 2)).isEqualTo(4);
        assertThat(t.offset(2, 99)).isEqualTo(5);
        assertThat(t.lineEnd(4)).isEqualTo(9);
    }

    @Test
    void anUnclosedCommentOrLiteralRunsToTheEnd() {
        assertThat(JavaText.of("a /* b").code(0, 6)).isEqualTo("a     ");
        assertThat(JavaText.of("a \"b\nc").code(0, 6)).isEqualTo("a \" \nc");
    }

    @Test
    void quotingEscapesAndCuts() {
        assertThat(Quote.of("a\"b\\c\nd\te")).isEqualTo("\"a\\\"b\\\\c\\nd\\te\"");
        assertThat(Quote.of("x\u202Ey\u0007")).isEqualTo("\"x\\u202Ey\\u0007\"");
        assertThat(Quote.of("abcdef", 3)).isEqualTo("\"abc…\"");
        assertThat(Quote.of("😀😀", 1)).isEqualTo("\"😀…\"");
        assertThat(Quote.cut("abcdef", 4)).isEqualTo("abc…");
        assertThat(Quote.cut("ab😀c", 4)).isEqualTo("ab…");
        assertThat(Quote.cut("abc", 4)).isEqualTo("abc");
    }

    @Test
    void loopsCoverTheirBodiesAndForEachArguments() {
        String src = "for (X x : load()) { a(); }\nwhile (more()) b();\nlist.forEach(c -> d());\nif (x) e();";
        JavaText t = JavaText.of(src);
        Loops loops = Loops.in(t, 0, t.length(), SignalRules.defaults());

        assertThat(loops.around(src.indexOf("load"))).isEmpty();
        assertThat(loops.around(src.indexOf("a()")).orElseThrow().label()).isEqualTo("for loop");
        assertThat(loops.around(src.indexOf("more")).orElseThrow().label()).isEqualTo("while loop");
        assertThat(loops.around(src.indexOf("b()")).orElseThrow().headerLine()).isEqualTo(2);
        assertThat(loops.around(src.indexOf("-> d()") + 3).orElseThrow().label())
                .isEqualTo(".forEach(...)");
        assertThat(loops.around(src.indexOf("e()", src.indexOf("if (")))).isEmpty();
    }

    @Test
    void nestedBracelessLoopsAndUnclosedBracketsStayLinear() {
        String nested = "for (;;) ".repeat(200_000) + "a();\n" + "catch (".repeat(200_000);
        JavaText t = JavaText.of(nested);

        Loops loops = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(20), () -> Loops.in(t, 0, t.length(), SignalRules.defaults()));
        List<CatchClauses.CatchClause> clauses = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(20), () -> CatchClauses.in(t));

        assertThat(loops.isEmpty()).isFalse();
        assertThat(clauses).isEmpty();
    }

    @Test
    void theInnermostLoopIsGivenAndKeywordsAsMembersAreNotLoops() {
        String src = "do { for (;;) { a(); } } while (b());\nx.for(1); c();";
        JavaText t = JavaText.of(src);
        Loops loops = Loops.in(t, 0, t.length(), SignalRules.defaults());

        assertThat(loops.around(src.indexOf("a()")).orElseThrow().label()).isEqualTo("for loop");
        assertThat(loops.around(src.indexOf("c()"))).isEmpty();
    }

    @Test
    void catchClausesGiveTheirTypesAndEmptiness() {
        JavaText t =
                JavaText.of("try { } catch (final @Ann(\"x\") A | b.B e) {\n // only\n}\ntry {} catch (C c) { f(); }");

        List<CatchClauses.CatchClause> clauses = CatchClauses.in(t);

        assertThat(clauses).hasSize(2);
        assertThat(clauses.get(0).types()).containsExactly("A", "b.B");
        assertThat(clauses.get(0).empty()).isTrue();
        assertThat(clauses.get(0).commentOnly()).isTrue();
        assertThat(clauses.get(0).endLine()).isEqualTo(3);
        assertThat(clauses.get(1).types()).containsExactly("C");
        assertThat(clauses.get(1).empty()).isFalse();
        assertThat(CatchClauses.in(JavaText.of("int catcher; mycatch (x) {}"))).isEmpty();
    }

    @Test
    void parametersAreReadFromTheSignature() {
        assertThat(Parameters.of(
                        "public <T> Map<K, V> get(final @Bind(\"o\") long orgId, Map<String, List<X>> m)", "get"))
                .hasValueSatisfying(ps -> assertThat(ps)
                        .containsExactly(
                                new Parameters.Parameter("long", "orgId"),
                                new Parameters.Parameter("Map<String, List<X>>", "m")));
        assertThat(Parameters.of("List<X> all()", "all"))
                .hasValueSatisfying(ps -> assertThat(ps).isEmpty());
        assertThat(Parameters.of("no list here", "x")).isEmpty();
    }

    @Test
    void configKeysFollowEachFormat() {
        assertThat(ConfigKeys.properties("a.b=1\n# c=2\nd\\ e : 3\nlong=x\\\n  y=4\n"))
                .isEqualTo(Map.of("a.b", 1, "d\\ e", 3, "long", 4));
        assertThat(ConfigKeys.yaml("a:\n  b: |\n    c: no\n  d: 1\nlist:\n  - name: x\n---\ne: 2\n")
                        .keySet())
                .containsExactly("a", "a.b", "a.d", "list", "list.name", "e");
        assertThat(ConfigKeys.hocon("a {\n  b = 1\n  c { d: 2 }\n}\ne = 3\n").keySet())
                .containsExactly("a", "a.b", "a.c", "e");
    }
}
