package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TextTest {
    @Test
    void keepsPlainTextNewlinesAndTabs() {
        assertThat(Text.clean("line one\n\tline two", 100)).isEqualTo("line one\n\tline two");
    }

    @Test
    void removesControlFormatAndSeparatorCharacters() {
        String raw = "a\u001b[31mb\u0000c‮d​e f g\r\u007fhi";
        assertThat(Text.clean(raw, 100)).isEqualTo("a[31mbcdefghi");
    }

    @Test
    void removesUnpairedSurrogatesButKeepsPairs() {
        assertThat(Text.clean("a\ud800b😀c", 100)).isEqualTo("ab😀c");
    }

    @Test
    void trims() {
        assertThat(Text.clean("  \n padded \t ", 100)).isEqualTo("padded");
    }

    @Test
    void textAtTheLimitIsNotCut() {
        assertThat(Text.clean("x".repeat(10), 10)).isEqualTo("x".repeat(10));
    }

    @Test
    void textOverTheLimitIsCutWithAMarkWithinTheLimit() {
        String cut = Text.clean("x".repeat(11), 10);
        assertThat(cut).hasSize(10).isEqualTo("x".repeat(9) + Text.CUT_MARK);
    }

    @Test
    void theCutNeverSplitsASurrogatePair() {
        String raw = "abcdefgh😀rest";
        // The limit falls between the two halves of the emoji
        String cut = Text.clean(raw, 10);
        assertThat(cut).isEqualTo("abcdefgh" + Text.CUT_MARK);
        assertThat(cut.chars()).noneMatch(c -> Character.isSurrogate((char) c.intValue()));
    }

    @Test
    void theCutDropsTrailingSpaceBeforeTheMark() {
        assertThat(Text.clean("abcd      efgh", 8)).isEqualTo("abcd" + Text.CUT_MARK);
    }

    @Test
    void cleanLineTurnsNewlinesAndTabsIntoSpaces() {
        assertThat(Text.cleanLine("a\nb\tc\rd", 100)).isEqualTo("a b c d");
    }
}
