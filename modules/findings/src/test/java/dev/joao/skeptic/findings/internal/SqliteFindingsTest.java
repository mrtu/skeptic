package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.SubmissionSinkContract;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;

/** SQLite implementation passes the submission sink contract. */
public final class SqliteFindingsTest extends SubmissionSinkContract {

    private @Nullable TestDatabase db;
    private @Nullable GitObjects git;

    @Override
    protected Findings create(GitObjects git, DiffSource diffs) {
        TestDatabase created = TestDatabase.create(FindingsModule.SCHEMA);
        db = created;
        this.git = git;
        // Through the public factory, so the test covers what the app wires
        var store = FindingsModule.store(created.dataSource(), git, diffs, new UlidGenerator(new MutableClock()));
        return new Findings(store.submissions(), store.query());
    }

    @Override
    protected void merge(Findings store, FindingKey key) {
        History.seed(
                database().dataSource(),
                seeded -> seeded.sql("UPDATE finding SET origin = 'BOTH', status = 'OPEN' WHERE key = ?")
                        .param(key.value())
                        .update());
    }

    @Override
    protected void userEdits(Findings store, FindingKey key) {
        GitObjects objects = java.util.Objects.requireNonNull(git);
        var edits = FindingsModule.pendingEdits(
                database().dataSource(), objects, new UlidGenerator(new MutableClock()), new MutableClock());
        assertThat(edits.changeSeverity(key, Severity.NIT, "joao")).isInstanceOf(EditOutcome.Recorded.class);
    }

    private TestDatabase database() {
        return java.util.Objects.requireNonNull(db);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }
}
