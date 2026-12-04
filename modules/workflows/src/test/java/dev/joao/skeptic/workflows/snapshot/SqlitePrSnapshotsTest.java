package dev.joao.skeptic.workflows.snapshot;

import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.testing.PrSnapshotsContract;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.internal.snapshot.SqlitePrSnapshots;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** {@link SqlitePrSnapshots} honours {@link PrSnapshotsContract}. */
final class SqlitePrSnapshotsTest extends PrSnapshotsContract {

    private TestDatabase db;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(new ModuleSchema("workflows", 1));
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    @Override
    protected PrSnapshots create() {
        return new SqlitePrSnapshots(db.dataSource());
    }
}
