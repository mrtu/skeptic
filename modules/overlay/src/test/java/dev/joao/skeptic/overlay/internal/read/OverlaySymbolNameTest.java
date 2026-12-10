package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OverlaySymbolNameTest {
    private static OverlaySymbolName parse(String raw) {
        return OverlaySymbolName.parse(raw).orElseThrow();
    }

    @Test
    void aType() {
        OverlaySymbolName n = parse("a.b.Outer$Inner");
        assertThat(n.type()).isEqualTo("a.b.Outer.Inner");
        assertThat(n.member()).isEmpty();
        assertThat(n.isType()).isTrue();
        assertThat(n.key()).isEqualTo("a.b.Outer.Inner");
        assertThat(n.params()).isEmpty();
    }

    @Test
    void aMemberWithoutParameters() {
        OverlaySymbolName n = parse("a.b.C#run");
        assertThat(n.key()).isEqualTo("a.b.C#run");
        assertThat(n.isType()).isFalse();
        assertThat(n.params()).isEmpty();
    }

    @Test
    void parametersAreKeptAsSimpleTypeNames() {
        assertThat(parse(
                                "a.b.C#m(java.lang.String, int[], a.b.Outer$Inner, java.util.Map<java.lang.String,java.util.List<x.Y>>, x.Z...)")
                        .params())
                .contains(List.of("String", "int[]", "Inner", "Map", "Z[]"));
        assertThat(parse("a.b.C#m()").params()).contains(List.of());
    }

    @Test
    void whitespaceIsIgnored() {
        assertThat(parse(" a.b.C # m ( int , int ) ").params()).contains(List.of("int", "int"));
    }

    @Test
    void constructorsAndInitialisersParse() {
        assertThat(parse("a.b.C#<init>(int)").member()).isEqualTo("<init>");
    }

    @Test
    void notSymbols() {
        assertThat(OverlaySymbolName.parse("")).isEmpty();
        assertThat(OverlaySymbolName.parse("a..b")).isEmpty();
        assertThat(OverlaySymbolName.parse("a.b.C#")).isEmpty();
        assertThat(OverlaySymbolName.parse("a.b.C#m(int")).isEmpty();
        assertThat(OverlaySymbolName.parse("a.b.C#m(int)$lambda1")).isEmpty();
        assertThat(OverlaySymbolName.parse("a.b.C#m(int)x")).isEmpty();
        assertThat(OverlaySymbolName.parse("<script>#x")).isEmpty();
        assertThat(OverlaySymbolName.parse("a/b#c")).isEmpty();
    }

    @Test
    void sameParamsWhenEitherSideOmitsThem() {
        OverlaySymbolName none = parse("a.C#m");
        OverlaySymbolName ints = parse("a.C#m(int,int)");
        OverlaySymbolName qualified = parse("a.C#m(java.lang.Integer)");
        assertThat(none.sameParams(ints)).isTrue();
        assertThat(ints.sameParams(none)).isTrue();
        assertThat(ints.sameParams(parse("a.C#m(int, int)"))).isTrue();
        assertThat(ints.sameParams(parse("a.C#m(int)"))).isFalse();
        assertThat(qualified.sameParams(parse("a.C#m(Integer)"))).isTrue();
        assertThat(parse("a.C#m()").sameParams(parse("a.C#m(int)"))).isFalse();
    }

    @Test
    void recordCopiesItsParameterList() {
        java.util.ArrayList<String> params = new java.util.ArrayList<>(List.of("int"));
        OverlaySymbolName n = new OverlaySymbolName("a.C", "m", Optional.of(params));
        params.add("long");
        assertThat(n.params()).contains(List.of("int"));
    }
}
