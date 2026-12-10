package dev.joao.skeptic.workflows.internal.text;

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
}
