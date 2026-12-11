package dev.joao.skeptic.index.internal.entry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.index.entry.EntryPointCheck.CheckedField;
import dev.joao.skeptic.index.entry.EntryPointCheck.Status;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SchemaCheckTest {

    @TempDir
    Path root;

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static SchemaCheck.Registration registration(String type, String field, int line) {
        return new SchemaCheck.Registration(
                type, field, SymbolId.of("a.W#" + field + "()"), RepoPath.of("a/W.java"), line);
    }

    @Test
    void aSchemaBlockAndItsExtensionNameTheRootTypes() throws IOException {
        write("s/schema.graphqls", """
                schema {
                    query: RootQuery
                }
                type RootQuery {
                    one: Int
                }
                type Query {
                    notRoot: Int
                }
                """);
        write("s/more.graphqls", """
                extend schema {
                    mutation: RootMutation
                }
                extend type RootMutation {
                    two: Int
                }
                """);

        EntryPointCheck check = SchemaCheck.check(
                        root,
                        List.of(
                                registration("RootQuery", "one", 3),
                                registration("RootMutation", "extra", 4),
                                registration("Query", "notRoot", 5),
                                registration("Experiment", "name", 6)))
                .check()
                .orElseThrow();

        assertThat(check.schemaFiles()).isEqualTo(2);
        assertThat(check.fields())
                .extracting(CheckedField::status, f -> f.type() + "." + f.field(), CheckedField::at)
                .containsExactly(
                        tuple(Status.NO_RESOLVER, "RootMutation.two", "s/more.graphqls:5"),
                        tuple(Status.MATCHED, "RootQuery.one", "s/schema.graphqls:5"),
                        tuple(Status.NO_SCHEMA_FIELD, "RootMutation.extra", "a/W.java:4"));
        assertThat(check.matched().getFirst().resolver()).contains(SymbolId.of("a.W#one()"));
        assertThat(check.withoutResolver().getFirst().resolver()).isEmpty();
        assertThat(check.summary()).isEqualTo(new EntryPointCheck.Summary(2, 1, 1, 1));
        assertThat(check.summary().matchRate()).isEqualTo(0.5);
    }

    @Test
    void withoutASchemaBlockQueryAndMutationAreTheRootsAndExtensionsCount() throws IOException {
        write("a.graphqls", "type Query { a: Int }\ntype Mutation { m: Int }\n");
        write("b.graphqls", "extend type Query {\n  b: Int\n  a: Int\n}\n");

        EntryPointCheck check = SchemaCheck.check(
                        root, List.of(registration("Query", "a", 1), registration("Query", "b", 2)))
                .check()
                .orElseThrow();

        assertThat(check.fields())
                .extracting(CheckedField::status, f -> f.type() + "." + f.field(), CheckedField::at)
                .containsExactly(
                        tuple(Status.MATCHED, "Query.a", "a.graphqls:1"),
                        tuple(Status.NO_RESOLVER, "Mutation.m", "a.graphqls:2"),
                        tuple(Status.MATCHED, "Query.b", "b.graphqls:2"));
    }

    @Test
    void graphqlFilesCountAsSchemaFilesToo() throws IOException {
        write("a.graphql", "type Query { a: Int }");
        write("b.gql.txt", "type Query { b: Int }");

        EntryPointCheck check = SchemaCheck.check(root, List.of()).check().orElseThrow();

        assertThat(check.schemaFiles()).isEqualTo(1);
        assertThat(check.withoutResolver()).extracting(CheckedField::at).containsExactly("a.graphql:1");
    }

    @Test
    void operationDocumentsAreNotSchemasAndMixedFilesKeepTheirSchemaPart() throws IOException {
        write("ops/queries.graphql", "query Q { a }\nfragment F on Query { a }\n");
        write("mixed.graphqls", "query Q { a }\ntype Query {\n  a: Int\n}\n");

        SchemaCheck.Outcome outcome = SchemaCheck.check(root, List.of());

        assertThat(outcome.check().orElseThrow().schemaFiles()).isEqualTo(1);
        assertThat(outcome.check().orElseThrow().withoutResolver())
                .extracting(CheckedField::at)
                .containsExactly("mixed.graphqls:3");
        assertThat(outcome.notes())
                .containsExactly("Schema check: mixed.graphqls mixes operations with schema definitions, only the"
                        + " schema definitions read.");
    }

    @Test
    void noSchemaFileMeansNoCheck() throws IOException {
        write("x/readme.txt", "type Query { a: Int }");

        SchemaCheck.Outcome outcome = SchemaCheck.check(root, List.of(registration("Query", "a", 1)));

        assertThat(outcome.check()).isEmpty();
        assertThat(outcome.notes()).isEmpty();
    }

    @Test
    void anUnparseableFileIsANoteAndTheOthersAreChecked() throws IOException {
        write("a.graphqls", "type Query { a: Int }");
        write("b.graphqls", "type Query { b: ");

        SchemaCheck.Outcome outcome = SchemaCheck.check(root, List.of(registration("Query", "a", 1)));

        assertThat(outcome.check().orElseThrow().schemaFiles()).isEqualTo(1);
        assertThat(outcome.check().orElseThrow().matched())
                .extracting(CheckedField::field)
                .containsExactly("a");
        assertThat(outcome.notes()).singleElement().asString().startsWith("Schema check: b.graphqls does not parse");
    }

    @Test
    void onlyUnparseableFilesMeanNoCheckWithANote() throws IOException {
        write("b.graphqls", "}}} not graphql");

        SchemaCheck.Outcome outcome = SchemaCheck.check(root, List.of(registration("Query", "a", 1)));

        assertThat(outcome.check()).isEmpty();
        assertThat(outcome.notes()).hasSize(1);
    }

    @Test
    void filesOverTheCapsAreLeftOutWithANote() throws IOException {
        write("a.graphqls", "type Query { a: Int }");
        write("b.graphqls", "type Query { b: Int }");
        write("c.graphqls", "type Query { c: Int }\n# " + "x".repeat(100));

        SchemaCheck.Outcome perFile = SchemaCheck.check(root, List.of(), 10, 50, 1_000);
        assertThat(perFile.check().orElseThrow().fields())
                .extracting(CheckedField::field)
                .containsExactly("a", "b");
        assertThat(perFile.notes()).singleElement().asString().contains("c.graphqls is over 50 bytes");

        SchemaCheck.Outcome count = SchemaCheck.check(root, List.of(), 1, 1_000, 1_000);
        assertThat(count.check().orElseThrow().fields())
                .extracting(CheckedField::field)
                .containsExactly("a");
        assertThat(count.notes()).singleElement().asString().contains("3 schema files, only the first 1 read");

        SchemaCheck.Outcome total = SchemaCheck.check(root, List.of(), 10, 1_000, 30);
        assertThat(total.check().orElseThrow().fields())
                .extracting(CheckedField::field)
                .containsExactly("a");
        assertThat(total.notes()).singleElement().asString().contains("b.graphqls and later files left out");
    }
}
