package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.SubmissionSinkContract;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.TestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQLite implementation passes the submission sink contract. */
public final class SqliteFindingsTest extends SubmissionSinkContract {

    private TestDatabase db;

    @Override
    protected Findings create(GitObjects git, DiffSource diffs) {
        db = TestDatabase.create(new ModuleSchema("findings", 1));
        var jdbc = db.jdbc();
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.dataSource()));
        var ids = new UlidGenerator(new MutableClock());
        var store = new SqliteFindings(jdbc, tx, git, diffs, ids);
        return new Findings(store, store);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }
}
