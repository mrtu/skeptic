package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.index.entry.EntryPointCheck.CheckedField;
import dev.joao.skeptic.index.internal.entry.SchemaCheck;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The schema check of an index run: stored with the run, in its report, and never failing the run. */
class EntryPointCheckStoreTest {

    private static final CommitSha COMMIT = IndexFixture.sha('c');
    private static final CommitSha OTHER = IndexFixture.sha('d');

    private static final String WIRING = """
            package app;
            public class W {
                public static class Builder {
                    public Builder dataFetcher(String field, Fetcher fetcher) { return this; }
                }
                public interface Fetcher { Object get(Object env); }
                static Builder newTypeWiring(String type) { return new Builder(); }
                Object a(Object env) { return null; }
                void wire() {
                    newTypeWiring("Query").dataFetcher("a", this::a).dataFetcher("b", this::a);
                }
            }
            """;

    @TempDir
    Path temp;

    private IndexFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new IndexFixture(temp);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    private IndexReport index(CommitSha commit, Map<String, String> schemas) {
        Map<String, String> sources = new HashMap<>(schemas);
        sources.put("app/W.java", WIRING);
        return fixture.index(commit, sources);
    }

    private int checkRows() {
        return JdbcClient.create(fixture.database.dataSource())
                .sql("SELECT count(*) FROM entry_point_check")
                .query(Integer.class)
                .single();
    }

    @Test
    void hostileSchemasAreNotesAndTheRunIsReady() {
        IndexReport report = index(
                COMMIT,
                Map.of(
                        "schema/big.graphqls",
                                "type Query { big: Int }\n#" + "x".repeat((int) SchemaCheck.MAX_FILE_BYTES),
                        "schema/bad.graphqls", "type Query { a: ",
                        "schema/good.graphqls", "type Query {\n  a: Int\n}\n"));

        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.error())
                .hasValueSatisfying(note -> assertThat(note)
                        .contains("Schema check: schema/big.graphqls is over 1048576 bytes, left out.")
                        .contains("Schema check: schema/bad.graphqls does not parse, left out"));
        EntryPointCheck check = fixture.store().entryPointCheck(COMMIT).orElseThrow();
        assertThat(check.schemaFiles()).isEqualTo(1);
        assertThat(check.fields())
                .extracting(CheckedField::status, CheckedField::field, CheckedField::at)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                EntryPointCheck.Status.MATCHED, "a", "schema/good.graphqls:2"),
                        org.assertj.core.groups.Tuple.tuple(
                                EntryPointCheck.Status.NO_SCHEMA_FIELD, "b", "app/W.java:10"));
        assertThat(report.entryPointCheck()).contains(new EntryPointCheck.Summary(1, 1, 0, 1));
        assertThat(fixture.store().report(COMMIT).orElseThrow().entryPointCheck())
                .isEqualTo(report.entryPointCheck());
    }

    @Test
    void aCommitWithoutSchemaFilesHasNoCheck() {
        IndexReport report = index(COMMIT, Map.of());

        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.entryPointCheck()).isEmpty();
        assertThat(fixture.store().entryPointCheck(COMMIT)).isEmpty();
        assertThat(fixture.store().entryPointCheck(OTHER)).isEmpty();
    }

    @Test
    void aReindexReplacesTheCheckAndPruneAndFailureDropIt() {
        index(COMMIT, Map.of("s.graphqls", "type Query { a: Int }"));
        index(COMMIT, Map.of("s.graphqls", "type Query { a: Int b: Int c: Int }"));

        assertThat(fixture.store().entryPointCheck(COMMIT).orElseThrow().matched())
                .extracting(CheckedField::field)
                .containsExactly("a", "b");
        assertThat(checkRows()).isEqualTo(3);

        // A failed run keeps none of its rows
        IndexStore store = fixture.store();
        long failing = store.begin(OTHER, Instant.EPOCH);
        store.ready(
                failing,
                new IndexStore.Completion(
                        1,
                        0,
                        1.0,
                        0,
                        Map.of(),
                        java.util.List.of(),
                        0,
                        java.util.Optional.empty(),
                        java.util.OptionalLong.empty(),
                        0,
                        java.util.Optional.of(new EntryPointCheck(1, java.util.List.of()))),
                Instant.EPOCH);
        assertThat(store.entryPointCheck(OTHER)).contains(new EntryPointCheck(1, java.util.List.of()));
        store.failed(failing, "boom", Instant.EPOCH);
        assertThat(store.entryPointCheck(OTHER)).isEmpty();

        store.prune(Set.of());
        assertThat(checkRows()).isZero();
        assertThat(store.entryPointCheck(COMMIT)).isEmpty();
    }
}
