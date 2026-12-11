package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** An entry's {@code name} and {@code kind} split for the join (overlay format §1.4). */
class EntryNameTest {
    private static EntryName parse(String name, String kind) {
        return EntryName.parse(name, kind).orElseThrow();
    }

    private static OverlaySymbolName symbol(String id) {
        return OverlaySymbolName.parse(id).orElseThrow();
    }

    @Test
    void aMemberKindEndsInTheMember() {
        for (String kind : List.of("method", "field", "variable", "constant", "property")) {
            assertThat(parse("Outer.Inner.run", kind))
                    .as(kind)
                    .isEqualTo(new EntryName(List.of("Outer", "Inner"), "run"));
        }
        assertThat(parse("Foo.Foo", "constructor")).isEqualTo(new EntryName(List.of("Foo"), "<init>"));
    }

    @Test
    void aTypeKindIsAllTypes() {
        for (String kind : List.of("class", "interface", "enum", "record", "annotation")) {
            assertThat(parse("Outer.Inner", kind)).as(kind).isEqualTo(new EntryName(List.of("Outer", "Inner"), ""));
        }
        assertThat(parse("Foo", "class").isType()).isTrue();
        assertThat(parse("Foo.bar", "method").isType()).isFalse();
    }

    @Test
    void aLowerCaseNamespacePrefixIsDropped() {
        assertThat(parse("svc.FooService.bar", "method")).isEqualTo(new EntryName(List.of("FooService"), "bar"));
        assertThat(parse("rpc2.Style", "annotation")).isEqualTo(new EntryName(List.of("Style"), ""));
        assertThat(parse("Svc.FooService.bar", "method"))
                .as("not lower case: a type")
                .isEqualTo(new EntryName(List.of("Svc", "FooService"), "bar"));
        assertThat(parse("mdl", "class")).as("a lone segment is the name").isEqualTo(new EntryName(List.of("mdl"), ""));
        assertThat(parse("s_x.Foo", "class"))
                .as("a prefix is letters and digits")
                .isEqualTo(new EntryName(List.of("s_x", "Foo"), ""));
        assertThat(EntryName.parse("2x.Foo", "class"))
                .as("not a prefix, nor a Java name")
                .isEmpty();
    }

    @Test
    void namesTheJoinCanNotUseAreEmpty() {
        assertThat(EntryName.parse("useThing", "hook")).isEmpty();
        assertThat(EntryName.parse("App", "component")).isEmpty();
        assertThat(EntryName.parse("Foo.bar", "")).isEmpty();
        assertThat(EntryName.parse("bar", "method")).as("no type").isEmpty();
        assertThat(EntryName.parse("wm.app", "method"))
                .as("only a prefix before it")
                .isEmpty();
        assertThat(EntryName.parse("Foo..bar", "method")).isEmpty();
        assertThat(EntryName.parse("Foo.bar()", "method")).isEmpty();
        assertThat(EntryName.parse("Foo.", "class")).isEmpty();
        assertThat(EntryName.parse("A.b".repeat(400), "method"))
                .as("over the name limit")
                .isEmpty();
    }

    @Test
    void theKeyIsTheInnermostTypeAndMember() {
        assertThat(parse("Outer.Inner.run", "method").key()).isEqualTo("Inner#run");
        assertThat(parse("Outer.Inner", "class").key()).isEqualTo("Inner");
        assertThat(parse("Outer.Inner.run", "method").key())
                .isEqualTo(symbol("a.b.Outer$Inner#run(int)").simpleKey());
    }

    @Test
    void anEntryNamesASymbolWhoseTypeEndsInItsTypes() {
        EntryName inner = parse("Inner.run", "method");
        EntryName qualified = parse("Outer.Inner.run", "method");
        assertThat(inner.names(symbol("a.b.Outer$Inner#run(int)"))).isTrue();
        assertThat(qualified.names(symbol("a.b.Outer$Inner#run(int)"))).isTrue();
        assertThat(qualified.names(symbol("a.b.Other$Inner#run(int)"))).isFalse();
        assertThat(qualified.names(symbol("Inner#run()")))
                .as("fewer types than the entry")
                .isFalse();
        assertThat(inner.names(symbol("a.b.Outer$Inner#walk(int)"))).isFalse();
        assertThat(parse("Outer.Inner", "class").names(symbol("a.b.Outer$Inner")))
                .isTrue();
        assertThat(parse("Outer.Inner", "class").names(symbol("a.b.Outer$Inner#run()")))
                .isFalse();
        assertThat(parse("Foo.Foo", "constructor").names(symbol("a.Foo#<init>(int)")))
                .isTrue();
    }

    @Test
    void theRecordCopiesItsTypes() {
        java.util.ArrayList<String> types = new java.util.ArrayList<>(List.of("A"));
        EntryName name = new EntryName(types, "m");
        types.add("B");
        assertThat(name.types()).containsExactly("A");
        assertThat(Optional.of(name)).contains(new EntryName(List.of("A"), "m"));
    }
}
