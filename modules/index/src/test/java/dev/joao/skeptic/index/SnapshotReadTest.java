package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.store.SqliteDataSources;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * A snapshot reads one state of {@code index.db} however many statements it runs (FIX-18 F15-1): a re-index swapped
 * in or a prune that lands mid-query is not seen until the snapshot ends. The reads run on a connection of their own, as
 * the app's queries do, while the writes go through the fixture's.
 */
class SnapshotReadTest {

    private static final CommitSha A = IndexFixture.sha('a');
    private static final SymbolId TARGET = SymbolId.of("p.Q#target()");
    private static final Map<String, String> CALLS =
            Map.of("p/Q.java", "package p; class Q { void target() {} void caller() { target(); } }");
    private static final Map<String, String> NO_CALLS =
            Map.of("p/Q.java", "package p; class Q { void target() {} void caller() {} }");

    @TempDir
    Path temp;

    private IndexFixture fixture;
    private SingleConnectionDataSource reads;
    private SqliteCodeFacts facts;

    @BeforeEach
    void open() {
        fixture = new IndexFixture(temp);
        reads = new SingleConnectionDataSource(SqliteDataSources.url(fixture.database.file()), true);
        facts = new SqliteCodeFacts(reads);
    }

    @AfterEach
    void close() {
        reads.destroy();
        fixture.close();
    }

    private record Reads(Optional<IndexStatus> status, List<ReferenceFact> references) {}

    @Test
    void aReindexSwappedInMidSnapshotIsNotSeenUntilItEnds() {
        fixture.index(A, CALLS);
        long before = facts.status(A).orElseThrow().run();

        List<Reads> seen = facts.snapshot(f -> {
            Reads first = new Reads(f.status(A), f.referencesTo(A, TARGET));
            assertThat(fixture.index(A, NO_CALLS).state()).isEqualTo(IndexStatus.State.READY);
            return List.of(first, new Reads(f.status(A), f.referencesTo(A, TARGET)));
        });

        assertThat(seen.get(0).references()).hasSize(1);
        assertThat(seen.get(1)).isEqualTo(seen.get(0));
        assertThat(facts.referencesTo(A, TARGET)).as("after the snapshot").isEmpty();
        assertThat(facts.status(A).orElseThrow().run()).isGreaterThan(before);
    }

    @Test
    void aPruneMidSnapshotIsNotSeenUntilItEnds() {
        fixture.index(A, CALLS);

        List<Integer> sizes = facts.snapshot(f -> {
            int first = f.referencesTo(A, TARGET).size();
            assertThat(fixture.store().prune(Set.of())).containsExactly(A);
            int second;
            try (Stream<ReferenceFact> all = f.references(A)) {
                second = (int) all.filter(r -> r.target().equals(TARGET)).count();
            }
            return List.of(first, second, f.status(A).isPresent() ? 1 : 0);
        });

        assertThat(sizes).containsExactly(1, 1, 1);
        assertThat(facts.status(A)).as("after the snapshot").isEmpty();
    }

    @Test
    void aNestedSnapshotJoinsTheOuterOne() {
        fixture.index(A, CALLS);

        int inner = facts.snapshot(outer -> {
            outer.status(A); // the snapshot starts at its first read
            fixture.store().prune(Set.of());
            return outer.snapshot(f -> f.referencesTo(A, TARGET).size());
        });

        assertThat(inner).isEqualTo(1);
    }

    @Test
    void aSnapshotThatThrowsLeavesTheConnectionUsable() {
        fixture.index(A, CALLS);

        try {
            facts.snapshot(f -> {
                f.status(A);
                throw new IllegalStateException("query failed");
            });
        } catch (IllegalStateException expected) {
            assertThat(expected).hasMessage("query failed");
        }
        fixture.store().prune(Set.of());

        assertThat(facts.status(A))
                .as("a later read sees the prune, so no transaction was left open")
                .isEmpty();
    }

    @Test
    void referencesOfKindsAreFilteredByTheQuery() throws NoSuchMethodException {
        assertThat(SqliteCodeFacts.class
                        .getMethod("references", CommitSha.class, Set.class)
                        .getDeclaringClass())
                .as("filtered by the store, not by the interface's default over every reference")
                .isEqualTo(SqliteCodeFacts.class);
        fixture.index(
                A,
                Map.of(
                        "p/Q.java",
                        "package p; class Q { int f; Q make() { return new Q(); } void target() {}"
                                + " void caller() { target(); f = 1; Runnable r = this::target; } }"));

        List<ReferenceKind> kinds;
        try (Stream<ReferenceFact> some = facts.references(A, Set.of(ReferenceKind.CALL, ReferenceKind.METHOD_REF))) {
            kinds = some.map(ReferenceFact::kind).toList();
        }
        List<ReferenceKind> all;
        try (Stream<ReferenceFact> every = facts.references(A)) {
            all = every.map(ReferenceFact::kind).toList();
        }

        assertThat(all).contains(ReferenceKind.FIELD_ACCESS, ReferenceKind.TYPE_USE);
        assertThat(kinds).containsExactlyInAnyOrder(ReferenceKind.CALL, ReferenceKind.METHOD_REF);
        try (Stream<ReferenceFact> none = facts.references(A, Set.of())) {
            assertThat(none).isEmpty();
        }
    }
}
