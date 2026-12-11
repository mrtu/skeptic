package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.TodoWithoutTicketDetector;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class TodoWithoutTicketDetectorTest {
    private static List<Signal> signals(String path, String base, String head) {
        return Pr.of(Map.of(path, base), Map.of(path, head)).signals(new TodoWithoutTicketDetector());
    }

    private static String java(String line) {
        return src("package a;", "class Foo {", "    " + line, "}");
    }

    @Test
    void anAddedTodoWithoutATicketIsASignal() {
        assertThat(signals("a/Foo.java", java("int a;"), java("int a; // TODO tidy this up")))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.kind()).isEqualTo("todo-without-ticket");
                    assertThat(s.line()).isEqualTo(OptionalInt.of(3));
                    assertThat(s.message()).startsWith("TODO without a ticket: \"// TODO tidy this up\"");
                });
    }

    @Test
    void aFixmeInABlockCommentIsASignal() {
        String head = src("package a;", "class Foo {", "    /*", "     * FIXME: slow", "     */", "}");

        assertThat(signals("a/Foo.java", java("int a;"), head))
                .singleElement()
                .satisfies(s -> assertThat(s.line()).isEqualTo(OptionalInt.of(4)));
    }

    @Test
    void aTodoWithATicketIsNotASignal() {
        assertThat(signals("a/Foo.java", java("int a;"), java("int a; // TODO PROJ-123 tidy this up")))
                .isEmpty();
        assertThat(signals("a/Foo.java", java("int a;"), java("int a; // TODO(#456) tidy")))
                .isEmpty();
        assertThat(signals("a/Foo.java", java("int a;"), java("int a; // TODO see https://example.com/x")))
                .isEmpty();
    }

    @Test
    void aTodoInAStringOrAnIdentifierIsNotAComment() {
        assertThat(signals("a/Foo.java", java("int a;"), java("String s = \"TODO later\";")))
                .isEmpty();
        assertThat(signals("a/Foo.java", java("int a;"), java("int a; // TODOS are listed elsewhere")))
                .isEmpty();
    }

    @Test
    void aTodoAlreadyThereIsNotASignal() {
        String base = src("package a;", "class Foo {", "    // TODO tidy", "    int a;", "}");
        String head = src("package a;", "class Foo {", "    // TODO tidy", "    int b;", "}");

        assertThat(signals("a/Foo.java", base, head)).isEmpty();
    }

    @Test
    void lineCommentFilesAreReadByTheirSyntax() {
        assertThat(signals("conf/app.yml", "a: 1\n", "a: 1\nb: 2 # TODO pick a value\n"))
                .singleElement()
                .satisfies(s -> assertThat(s.line()).isEqualTo(OptionalInt.of(2)));
        assertThat(signals("db/q.sql", "select 1;\n", "select 1;\n-- TODO index this\n"))
                .hasSize(1);
        assertThat(signals("notes.txt", "a\n", "a\nTODO nothing\n")).isEmpty();
    }
}
