package dev.joao.skeptic.workflows.text;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.workflows.internal.trace.TraceSteps;
import dev.joao.skeptic.workflows.internal.trace.TraceText;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** One cleaner, one rule, for the trace and "since the last review" (wave UXa review, X-2). */
class UntrustedTextTest {

    @Test
    void theTraceAndTheCommitLinesRemoveTheSameCodePoints() {
        List<String> differ = new ArrayList<>();
        for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++) {
            if (cp == '\t' || cp == '\n' || cp == '\r' || cp == 0x2028 || cp == 0x2029 || Character.isWhitespace(cp)) {
                continue;
            }
            String one = "a" + Character.toString(cp) + "b";
            boolean keptByLine = UntrustedText.line(one, 10).length() > 2;
            boolean keptByTrace = UntrustedText.strip(one).length() > 2;
            boolean keptByTraceStep = TraceText.clean(one, 10).orElse("").length() > 2;
            if (keptByLine != keptByTrace || keptByTrace != keptByTraceStep) {
                differ.add(Integer.toHexString(cp));
            }
        }
        assertThat(differ).isEmpty();
    }

    @Test
    void formatCharactersSeparatorsAndPrivateUseAreRemovedFromBoth() {
        String hostile = "a​b‮c﻿d­e" + Character.toString(0xE0041) + "fg͸h";
        assertThat(UntrustedText.line(hostile, 100)).isEqualTo("abcdefgh");
        assertThat(UntrustedText.strip(hostile)).isEqualTo("abcdefgh");
        assertThat(UntrustedText.line("one two three\r\nfour", 100)).isEqualTo("one two three  four");
        assertThat(UntrustedText.strip("one two")).isEqualTo("one\ntwo");
    }

    @Test
    void escapeSequencesGoWholeInBoth() {
        assertThat(UntrustedText.line("\u001B[31mred\u001B[0m \u001B]0;title\u0007x", 100))
                .isEqualTo("red x");
        assertThat(UntrustedText.strip("\u001B[31mred\u001B[0m \u001B]0;title\u0007x"))
                .isEqualTo("red x");
    }

    @Test
    void onlyTheStartOfAHugeInputIsLookedAt() {
        String huge = "z".repeat(UntrustedText.INPUT_MAX * 10);

        assertThat(UntrustedText.strip(huge)).hasSize(UntrustedText.INPUT_MAX);
        assertThat(UntrustedText.line(huge, TraceSteps.TEXT_MAX))
                .hasSize(TraceSteps.TEXT_MAX)
                .endsWith("…");
    }

    // --- The byte-bounded form the app's trace endpoint uses (FIX-27): its own rules, kept at least as strict ---

    @Test
    void theByteBoundedFormRemovesEscapesControlsBidiAndInvisibleCharacters() {
        assertThat(UntrustedText.cleanUtf8("a\u001b[1;31mb\u001b[0m\u001b]0;title\u0007c\u009b2Jd", 100))
                .isEqualTo("abcd");
        assertThat(UntrustedText.cleanUtf8("x‮y⁦z​w v u󠁁t\u0000s\u007Fr\u0085q", 100))
                .as("bidi, zero-width, separators, tags and controls go, as the trace endpoint removed them")
                .isEqualTo("xyzwvutsrq");
        assertThat(UntrustedText.cleanUtf8("tab\tand\nnewline", 100)).isEqualTo("tab\tand\nnewline");
        assertThat(UntrustedText.cleanUtf8("lone \ud800 surrogate", 100)).isEqualTo("lone  surrogate");
        assertThat(UntrustedText.cleanUtf8("emoji 😀 kept", 100)).isEqualTo("emoji 😀 kept");
        assertThat(UntrustedText.cleanUtf8("\u001b]unterminated osc", 100))
                .as("without an end only the introducer goes")
                .isEqualTo("unterminated osc");
        assertThat(UntrustedText.cleanUtf8("a\r\nb", 100))
                .as("a carriage return is a control")
                .isEqualTo("a\nb");
    }

    /** The trace endpoint's own rule before FIX-27 (the app's {@code TraceText.safe}), as the reference. */
    private static boolean endpointKept(int cp) {
        if (cp == '\t' || cp == '\n') {
            return true;
        }
        if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) {
            return false;
        }
        return switch (Character.getType(cp)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.UNASSIGNED,
                    Character.PRIVATE_USE -> false;
            default -> true;
        };
    }

    @Test
    void theByteBoundedFormKeepsNoCodePointTheTraceEndpointRemoved() {
        // At least as strict as the endpoint's own cleaner was, code point by code point
        List<String> laxer = new ArrayList<>();
        for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++) {
            String one = Character.toString(cp);
            boolean kept = UntrustedText.cleanUtf8("a" + one + "b", 100).contains(one);
            if (kept && !endpointKept(cp)) {
                laxer.add(Integer.toHexString(cp));
            }
        }
        assertThat(laxer).isEmpty();
    }

    @Test
    void anEscapeStringOfUpToAKibibyteGoesWhole() {
        // The trace endpoint searched 1,024 characters for a string's end: the shared cleaner removes as much
        String title = "t".repeat(1_000);
        assertThat(UntrustedText.cleanUtf8("a\u001b]0;" + title + "\u0007b", 4_096))
                .isEqualTo("ab");
        assertThat(UntrustedText.strip("a\u001bP" + title + "\u001b\\b")).isEqualTo("ab");
    }

    @Test
    void theByteBoundedCutIsInUtf8BytesNeverInsideACharacter() {
        String cut = UntrustedText.cleanUtf8("é".repeat(10), 9);
        assertThat(cut.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(9);
        assertThat(cut).isEqualTo("ééé…");
        assertThat(UntrustedText.cleanUtf8("short", 9)).isEqualTo("short");
        assertThat(UntrustedText.cleanUtf8("😀😀", 7))
                .as("a four-byte character is never split")
                .isEqualTo("😀…");
    }

    @Test
    void aLongInputFillsTheBytesAndIsMarkedCut() {
        // More than 4,096 characters looked at, so the bytes fill: the cut is marked, never silent
        String cut = UntrustedText.cleanUtf8("z".repeat(20_000), 4_096);
        assertThat(cut).hasSize(4_094).endsWith("…");
        // Escapes before the text do not eat the budget for what is shown
        String padded = "\u001b[0m".repeat(1_000) + "y".repeat(3_000);
        assertThat(UntrustedText.cleanUtf8(padded, 4_096)).isEqualTo("y".repeat(3_000));
        assertThat(UntrustedText.cleanUtf8("x".repeat(100_000) + "\u0000", 4_096))
                .as("nothing past the bound is looked at, and the output says it was cut")
                .endsWith("…");
    }

    @Test
    void hostileInputIsCleanedInLinearTime() {
        String c1 = "\u0090".repeat(400_000);
        String escapes = "\u001b]".repeat(200_000);
        long start = System.nanoTime();
        assertThat(UntrustedText.cleanUtf8(c1, 4_096))
                .as("nothing left but the mark of the cut")
                .isEqualTo("…");
        assertThat(UntrustedText.cleanUtf8(escapes, 4_096)).hasSizeLessThanOrEqualTo(4_096);
        assertThat(UntrustedText.strip(c1)).isEmpty();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - start)).isLessThan(java.time.Duration.ofSeconds(3));
    }
}
