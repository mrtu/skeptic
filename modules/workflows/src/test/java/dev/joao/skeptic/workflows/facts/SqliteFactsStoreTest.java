package dev.joao.skeptic.workflows.facts;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.FactsStoreContract;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The SQLite facts store honours {@link FactsStoreContract} and reads back what it saved from a new instance. */
final class SqliteFactsStoreTest extends FactsStoreContract {

    private @Nullable TestDatabase db;

    // The contract's @BeforeEach calls store() before any @BeforeEach of this class would run
    @Override
    protected FactsStore store() {
        db = TestDatabase.create(new ModuleSchema("workflows", 1));
        return FactsStores.sqlite(db.dataSource());
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void readsBackEveryFieldFromANewInstance() {
        CommitSha head = CommitSha.of("d".repeat(40));
        FactsPack pack = new FactsPack(
                PrNumber.of(7),
                head,
                CommitSha.of("e".repeat(40)),
                Instant.parse("2026-12-04T10:15:30.123456789Z"),
                List.of(
                        new Fact(
                                "F1",
                                FactKind.CI_CHECK,
                                FactSource.SNAPSHOT,
                                head,
                                "CI \"red\"",
                                "{\"b\":1,\"a\":[2]}"),
                        new Fact("F2", FactKind.MIGRATION, FactSource.GIT, head, "<script>x</script>", "{}")));
        factsStore.save(pack);

        FactsStore fresh = FactsStores.sqlite(Objects.requireNonNull(db).dataSource());
        assertThat(fresh.at(PrNumber.of(7), head)).hasValue(pack);
        assertThat(fresh.latest(PrNumber.of(7))).hasValue(pack);
        assertThat(fresh.at(PrNumber.of(7), CommitSha.of("f".repeat(40)))).isEmpty();
    }

    @Test
    void latestComparesTimesNotText() {
        // As text "10:00:00Z" sorts after "10:00:00.500Z", but it is earlier
        CommitSha a = CommitSha.of("a".repeat(40));
        CommitSha b = CommitSha.of("b".repeat(40));
        FactsPack later = new FactsPack(PrNumber.of(8), a, b, Instant.parse("2026-12-04T10:00:00.500Z"), List.of());
        FactsPack earlier = new FactsPack(PrNumber.of(8), b, b, Instant.parse("2026-12-04T10:00:00Z"), List.of());
        factsStore.save(later);
        factsStore.save(earlier);

        assertThat(factsStore.latest(PrNumber.of(8))).hasValue(later);
    }
}
