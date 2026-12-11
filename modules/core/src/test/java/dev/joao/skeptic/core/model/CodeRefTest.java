package dev.joao.skeptic.core.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class CodeRefTest {

    private static final CommitSha SHA = CommitSha.of("a".repeat(40));
    private static final RepoPath PATH = RepoPath.of("src/A.java");
    private static final SymbolId CALLER = SymbolId.of("a.A#run()");
    private static final SymbolId CALLEE = SymbolId.of("a.B#go(int)");
    private static final String HASH = "0".repeat(64);

    @Test
    void factoriesFillTheFieldsTheyName() {
        CodeRef lines = CodeRef.lines(SHA, Side.HEAD, PATH, LineRange.of(3, 4));
        assertThat(lines.path()).contains(PATH);
        assertThat(lines.lines()).contains(LineRange.of(3, 4));
        assertThat(lines.symbol()).isEmpty();
        assertThat(lines.callee()).isEmpty();
        assertThat(lines.anchoring()).isEqualTo(CodeRef.Anchoring.LINES);

        CodeRef file = CodeRef.file(SHA, Side.BASE, PATH);
        assertThat(file.lines()).isEmpty();
        assertThat(file.side()).isEqualTo(Side.BASE);
        assertThat(file.anchoring()).isEqualTo(CodeRef.Anchoring.FILE);

        CodeRef symbol = CodeRef.symbol(SHA, Side.HEAD, CALLER);
        assertThat(symbol.path()).isEmpty();
        assertThat(symbol.symbol()).contains(CALLER);
        assertThat(symbol.anchoring()).isEqualTo(CodeRef.Anchoring.SYMBOL);

        CodeRef declaration = CodeRef.declaration(SHA, Side.HEAD, CALLER, PATH, LineRange.of(1, 9));
        assertThat(declaration.anchoring()).isEqualTo(CodeRef.Anchoring.SYMBOL);
        assertThat(declaration.lines()).contains(LineRange.of(1, 9));

        CodeRef edge = CodeRef.edge(SHA, Side.HEAD, CALLER, CALLEE);
        assertThat(edge.symbol()).contains(CALLER);
        assertThat(edge.callee()).contains(CALLEE);
        assertThat(edge.path()).isEmpty();
        assertThat(edge.anchoring()).isEqualTo(CodeRef.Anchoring.EDGE);

        CodeRef call = CodeRef.call(SHA, Side.BASE, CALLER, CALLEE, PATH, LineRange.line(5));
        assertThat(call.lines()).contains(LineRange.line(5));
        assertThat(call.path()).contains(PATH);
        assertThat(call.anchoring()).isEqualTo(CodeRef.Anchoring.EDGE);
    }

    @Test
    void refusesShapesWithoutMeaning() {
        assertThatThrownBy(() -> new CodeRef(
                        SHA, Side.HEAD, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("path or a symbol");
        assertThatThrownBy(() -> new CodeRef(
                        SHA,
                        Side.HEAD,
                        Optional.empty(),
                        Optional.of(LineRange.line(1)),
                        Optional.of(CALLER),
                        Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lines need a path");
        assertThatThrownBy(() -> new CodeRef(
                        SHA, Side.HEAD, Optional.of(PATH), Optional.empty(), Optional.empty(), Optional.of(CALLEE)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("callee needs a symbol");
    }

    @Test
    void boundsAreInclusive() {
        assertThat(CodeRef.lines(SHA, Side.HEAD, PATH, LineRange.of(1, CodeRef.SPAN_MAX)))
                .isNotNull();
        assertThatThrownBy(() -> CodeRef.lines(SHA, Side.HEAD, PATH, LineRange.of(1, CodeRef.SPAN_MAX + 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CodeRef.lines(SHA, Side.HEAD, PATH, LineRange.line(CodeRef.LINE_MAX)))
                .isNotNull();
        assertThatThrownBy(() -> CodeRef.lines(SHA, Side.HEAD, PATH, LineRange.line(CodeRef.LINE_MAX + 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CodeRef.file(SHA, Side.HEAD, RepoPath.of("a".repeat(CodeRef.PATH_MAX))))
                .isNotNull();
        assertThatThrownBy(() -> CodeRef.file(SHA, Side.HEAD, RepoPath.of("a".repeat(CodeRef.PATH_MAX + 1))))
                .isInstanceOf(IllegalArgumentException.class);
        // Astral characters count once each, and each is 12 characters of the text form
        String astral = "😀".repeat(300);
        assertThat(CodeRef.file(SHA, Side.HEAD, RepoPath.of(astral))).isNotNull();
        assertThat(CodeRef.symbol(SHA, Side.HEAD, SymbolId.of("s".repeat(CodeRef.SYMBOL_MAX))))
                .isNotNull();
        assertThatThrownBy(() -> CodeRef.symbol(SHA, Side.HEAD, SymbolId.of("s".repeat(CodeRef.SYMBOL_MAX + 1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CodeRef.edge(SHA, Side.HEAD, CALLER, SymbolId.of("c".repeat(CodeRef.SYMBOL_MAX + 1))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesForbiddenCharactersInEachField() {
        assertThatThrownBy(() -> CodeRef.file(SHA, Side.HEAD, RepoPath.of("a‮b")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("path");
        assertThatThrownBy(() -> CodeRef.symbol(SHA, Side.HEAD, SymbolId.of("a​b")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("symbol");
        assertThatThrownBy(() -> CodeRef.edge(SHA, Side.HEAD, CALLER, SymbolId.of("a\u0007b")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("callee");
        assertThatThrownBy(() -> CodeRef.file(SHA, Side.HEAD, RepoPath.of("a\ud800b")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CodeRef.file(SHA, Side.HEAD, RepoPath.of("a b")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CodeRef.file(SHA, Side.HEAD, RepoPath.of("a b")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CodeRef.file(SHA, Side.HEAD, RepoPath.of("ab")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CodeRef.file(SHA, Side.HEAD, RepoPath.of("a b 日.txt"))).isNotNull();
    }

    @Test
    void theTextFormBoundCountsTheEncodedForm() {
        // 455 three-byte characters are 455 code points but 4,095 encoded characters, over the bound with the prefix
        assertThatThrownBy(() -> CodeRef.file(SHA, Side.HEAD, RepoPath.of("日".repeat(455))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("text form");
        assertThat(CodeRef.file(SHA, Side.HEAD, RepoPath.of("日".repeat(449)))).isNotNull();
    }

    @Test
    void anchorRefIsItsLinesAtItsCommitAndSide() {
        Anchor anchor = new Anchor(SHA, PATH, Side.BASE, LineRange.of(10, 12), HASH, AnchorRole.RELATED, true);
        assertThat(anchor.ref()).contains(CodeRef.lines(SHA, Side.BASE, PATH, LineRange.of(10, 12)));
    }

    @Test
    void anchorRefIsEmptyForAnAnchorARefCannotHold() {
        Anchor wide = new Anchor(SHA, PATH, Side.HEAD, LineRange.of(1, 6_000), HASH, AnchorRole.PRIMARY, false);
        assertThat(wide.ref()).isEmpty();
        Anchor bidi =
                new Anchor(SHA, RepoPath.of("a‮b.java"), Side.HEAD, LineRange.line(1), HASH, AnchorRole.PRIMARY, false);
        assertThat(bidi.ref()).isEmpty();
    }
}
