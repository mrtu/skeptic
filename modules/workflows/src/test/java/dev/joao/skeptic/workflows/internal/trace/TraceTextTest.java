package dev.joao.skeptic.workflows.internal.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TraceTextTest {

    @Test
    void removesAnsiEscapes() {
        assertThat(TraceText.strip("\u001B[1;31mred\u001B[0m")).isEqualTo("red");
        assertThat(TraceText.strip("a\u001B]8;;http://x\u001B\\link\u001B]8;;\u001B\\b"))
                .isEqualTo("alinkb");
        assertThat(TraceText.strip("a\u001B]0;title\u0007b")).isEqualTo("ab");
        assertThat(TraceText.strip("a\u009B2Jb")).isEqualTo("ab");
        assertThat(TraceText.strip("a\u001BPq#0;2;0;0;0\u001B\\b")).isEqualTo("ab");
        assertThat(TraceText.strip("a\u001B(Bb\u001B7c")).isEqualTo("abc");
        assertThat(TraceText.strip("trailing\u001B")).isEqualTo("trailing");
        // A string with no terminator: its introducer goes, the text stays
        assertThat(TraceText.strip("a\u001B]0;title b")).isEqualTo("a0;title b");
        assertThat(TraceText.strip("a\u009Fb c")).isEqualTo("ab c");
    }

    @Test
    void removesControlsButTabAndNewline() {
        assertThat(TraceText.strip("a\u0000b\u0007c\u0008d\re\u000Bf\u000Cg\u007Fh\u0085i\u009Fj\tk\nl"))
                .isEqualTo("abcdefghij\tk\nl");
    }

    @Test
    void removesBidiControlsAndLoneSurrogates() {
        assertThat(TraceText.strip(("" + u(0x202A) + "a" + u(0x202B) + "b" + u(0x202C) + "c" + u(0x202D) + "d"
                        + u(0x202E) + "e" + u(0x2066) + "f" + u(0x2067) + "g" + u(0x2068) + "h" + u(0x2069) + "i"
                        + u(0x200E) + "j" + u(0x200F) + "k" + u(0x061C) + "l")))
                .isEqualTo("abcdefghijkl");
        assertThat(TraceText.strip("x\uD800y\uDC00z😀")).isEqualTo("xyz😀");
    }

    @Test
    void keepsHtmlAsTextUnescaped() {
        assertThat(TraceText.clean("<script>alert('x')</script> &amp; é", 300))
                .contains("<script>alert('x')</script> &amp; é");
    }

    @Test
    void cutsAtCodePointsWithAnEllipsis() {
        assertThat(TraceText.cut("abc", 3)).isEqualTo("abc");
        assertThat(TraceText.cut("abcd", 3)).isEqualTo("ab…");
        assertThat(TraceText.cut("😀😀😀", 2)).isEqualTo("😀…");
        assertThat(TraceText.cut("abcd", 1)).isEqualTo("…");
        assertThatThrownBy(() -> TraceText.cut("a", 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cleanIsEmptyForBlankAndFirstLineTakesTheFirstLine() {
        assertThat(TraceText.clean((" \u0000" + u(0x202E) + " "), 10)).isEmpty();
        assertThat(TraceText.clean("", 10)).isEmpty();
        assertThat(TraceText.firstLine("\n  ls -la\r\nrm -rf /", 120)).contains("ls -la");
        assertThat(TraceText.firstLine("one", 2)).contains("o…");
    }

    /** One code point, so that no bidi control is ever written literally in this file. */
    private static String u(int codePoint) {
        return Character.toString(codePoint);
    }
}
