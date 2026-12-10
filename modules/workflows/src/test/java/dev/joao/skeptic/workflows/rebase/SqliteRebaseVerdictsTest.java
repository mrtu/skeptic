package dev.joao.skeptic.workflows.rebase;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.core.testing.RebaseVerdictsContract;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The SQLite verdicts honour the core contract, and outlive the store object that wrote them. */
final class SqliteRebaseVerdictsTest extends RebaseVerdictsContract {
    private final TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA);

    @Override
    protected RebaseVerdicts create() {
        return new SqliteRebaseVerdicts(db.dataSource());
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void aVerdictIsReadBackByAnotherStoreOverTheSameDatabaseToTheNanosecond() {
        RebaseRecord recorded = new RebaseRecord(
                PrNumber.of(7),
                CommitSha.of("a".repeat(40)),
                CommitSha.of("b".repeat(40)),
                RebaseResult.UNREACHABLE,
                Instant.parse("2026-12-10T10:00:00.123456789Z"));
        create().record(recorded);

        assertThat(create().forHead(PrNumber.of(7), CommitSha.of("b".repeat(40))))
                .contains(recorded);
    }

    @Test
    void theSameInstantFavoursTheLaterWrite() {
        RebaseVerdicts store = create();
        Instant at = Instant.parse("2026-12-10T10:00:00Z");
        store.record(new RebaseRecord(
                PrNumber.of(7),
                CommitSha.of("a".repeat(40)),
                CommitSha.of("c".repeat(40)),
                RebaseResult.SUBSTANTIVE,
                at));
        RebaseRecord later = new RebaseRecord(
                PrNumber.of(7),
                CommitSha.of("b".repeat(40)),
                CommitSha.of("c".repeat(40)),
                RebaseResult.REBASE_ONLY,
                at);
        store.record(later);

        assertThat(store.forHead(PrNumber.of(7), CommitSha.of("c".repeat(40)))).contains(later);
    }
}
