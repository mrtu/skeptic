package dev.joao.skeptic.analyse.internal.changes;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.BitSet;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CodeLinesTest {
    private static int[] codeLines(String... lines) {
        BitSet code = CodeLines.of(lines);
        return IntStream.rangeClosed(1, lines.length).filter(code::get).toArray();
    }

    @Test
    void blankAndCommentLinesHoldNoCode() {
        assertThat(codeLines(
                        "/*", " * Licence 2026", " */", "", "// note", "package a; // tail", "/** doc */ class A {}"))
                .containsExactly(6, 7);
    }

    @Test
    void codeAfterACommentClosesOnTheLineHoldsCode() {
        assertThat(codeLines("/* a", " b */ import x.A;", "/* c */")).containsExactly(2);
    }

    @Test
    void commentOpenersInsideLiteralsOpenNothing() {
        assertThat(codeLines("String a = \"/*\";", "char c = '\"';", "String b = \"\\\"/*\";", "int x;"))
                .containsExactly(1, 2, 3, 4);
    }

    @Test
    void textBlockLinesAreCodeEvenWhenTheyLookLikeComments() {
        assertThat(codeLines(
                        "String t = \"\"\"", "  /* not a comment", "  // nor this", "  \\\"\"\" still\"\"\";", "// c"))
                .containsExactly(1, 2, 3, 4);
    }
}
