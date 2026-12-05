package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.SubmissionSinkContract;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.store.TestDatabase;
import org.junit.jupiter.api.AfterEach;

/** SQLite implementation passes the submission sink contract. */
public final class SqliteFindingsTest extends SubmissionSinkContract {

    private TestDatabase db;

    @Override
    protected Findings create(GitObjects git, DiffSource diffs) {
        db = TestDatabase.create(FindingsModule.SCHEMA);
        // Through the public factory, so the test covers what the app wires
        var store = FindingsModule.store(db.dataSource(), git, diffs, new UlidGenerator(new MutableClock()));
        return new Findings(store.submissions(), store.query());
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }
}
