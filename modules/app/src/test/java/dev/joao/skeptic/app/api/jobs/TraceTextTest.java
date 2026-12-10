package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The trace slice's cleaner: the live trace's rules, with the wave UXa review's UX4-3 and UX4-5 closed. */
class TraceTextTest {

    @Test
    void escapesControlsBidiAndInvisibleCharactersGo() {
        assertThat(TraceText.clean("a\u001b[1;31mb\u001b[0m\u001b]0;title\u0007c\u009b2Jd", 100))
                .isEqualTo("abcd");
        assertThat(TraceText.clean("x‮y⁦z​w v u󠁁t\u0000s\u007fr\u0085q", 100)).isEqualTo("xyzwvutsrq");
        assertThat(TraceText.clean("tab\tand\nnewline", 100)).isEqualTo("tab\tand\nnewline");
        assertThat(TraceText.clean("lone \ud800 surrogate", 100)).isEqualTo("lone  surrogate");
        assertThat(TraceText.clean("emoji 😀 kept", 100)).isEqualTo("emoji 😀 kept");
        assertThat(TraceText.clean("\u001b]unterminated osc", 100))
                .as("without an end only the introducer goes")
                .isEqualTo("unterminated osc");
    }

    @Test
    void theCutIsInUtf8BytesNeverInsideACharacter() {
        String cut = TraceText.clean("é".repeat(10), 9);
        assertThat(cut.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(9);
        assertThat(cut).isEqualTo("ééé…");
        assertThat(TraceText.clean("short", 9)).isEqualTo("short");
    }

    @Test
    void hostileInputIsCleanedInLinearTime() {
        String c1 = "\u0090".repeat(400_000);
        String escapes = "\u001b]".repeat(200_000);
        long start = System.nanoTime();
        assertThat(TraceText.clean(c1, 4_096))
                .as("nothing left but the mark of the cut")
                .isEqualTo("…");
        assertThat(TraceText.clean(escapes, 4_096)).hasSizeLessThanOrEqualTo(4_096);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }
}
