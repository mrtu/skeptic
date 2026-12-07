package dev.joao.skeptic.core.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ValueTypesTest {
    @Test
    void commitShaMustBeFullLowercaseHex() {
        assertThat(CommitSha.of("a".repeat(40)).shortHex()).isEqualTo("aaaaaaaaaa");
        assertThatThrownBy(() -> CommitSha.of("abc")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CommitSha.of("A".repeat(40))).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/etc/passwd", "a/../b", "../x", "a//b", "./a", "a/./b", "a\0b", "a/", ""})
    void repoPathRejectsEscapes(String bad) {
        assertThatThrownBy(() -> RepoPath.of(bad)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Git and GitHub accept a backslash in a file name, and on the POSIX systems Skeptic runs on it is an ordinary
     * byte, never a separator, so {@code ..\x} is one segment and cannot escape (wave 3 review, F1-1).
     */
    @ParameterizedTest
    @ValueSource(strings = {"a\\b.txt", "dir\\sub/file", "..\\x", "x\\..\\y", "\\"})
    void repoPathHoldsABackslashAsAnOrdinaryCharacter(String path) {
        assertThat(RepoPath.of(path).value()).isEqualTo(path);
        assertThat(RepoPath.of(path).fileName()).isEqualTo(path.substring(path.lastIndexOf('/') + 1));
    }

    @Test
    void repoPathKeepsNormalPaths() {
        RepoPath p = RepoPath.of("polymon/handlers/X.java");
        assertThat(p.fileName()).isEqualTo("X.java");
        assertThat(p.isJava()).isTrue();
    }

    @Test
    void lineRanges() {
        assertThat(LineRange.of(3, 5).length()).isEqualTo(3);
        assertThat(LineRange.of(3, 5).overlaps(LineRange.line(5))).isTrue();
        assertThat(LineRange.of(3, 5).overlaps(LineRange.line(6))).isFalse();
        assertThat(LineRange.of(3, 5)).hasToString("3-5");
        assertThat(LineRange.line(7)).hasToString("7");
        assertThatThrownBy(() -> LineRange.of(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LineRange.of(5, 4)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void symbolIdParts() {
        SymbolId m = SymbolId.of("io.netspring.a.Foo$Inner#bar(java.lang.String,int)");
        assertThat(m.typeName()).isEqualTo("io.netspring.a.Foo$Inner");
        assertThat(m.member()).isEqualTo("bar(java.lang.String,int)");
        assertThat(m.simpleName()).isEqualTo("Foo$Inner#bar");
        assertThat(SymbolId.of("io.netspring.a.Foo").isType()).isTrue();
        assertThatThrownBy(() -> SymbolId.of("a b")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void findingFileIdRoundTrips() {
        FindingFileId id = FindingFileId.parse("18163-W12").orElseThrow();
        assertThat(id.pr()).isEqualTo(PrNumber.of(18163));
        assertThat(id.letter()).isEqualTo(Severity.WARNING);
        assertThat(id.n()).isEqualTo(12);
        assertThat(id).hasToString("18163-W12");
        assertThat(FindingFileId.parse("18163-X1")).isEmpty();
        assertThat(FindingFileId.parse("18163-W0")).isEmpty();
        assertThat(FindingFileId.parse("W1")).isEmpty();
    }

    @Test
    void findingFileIdsSortBySeverityThenNumber() {
        var b2 = FindingFileId.parse("1-B2").orElseThrow();
        var w1 = FindingFileId.parse("1-W1").orElseThrow();
        var w10 = FindingFileId.parse("1-W10").orElseThrow();
        var w2 = FindingFileId.parse("1-W2").orElseThrow();
        assertThat(java.util.stream.Stream.of(w10, w2, b2, w1).sorted()).containsExactly(b2, w1, w2, w10);
    }

    @Test
    void dispositionLabels() {
        assertThat(Disposition.fromLabel(" not relevant ")).contains(Disposition.NOT_RELEVANT);
        assertThat(Disposition.fromLabel("Carried forward")).isEmpty();
        assertThat(Disposition.REGRESSED.keepsFindingOpen()).isTrue();
        assertThat(Disposition.VOIDED.keepsFindingOpen()).isFalse();
    }
}
