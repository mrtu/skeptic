package dev.joao.skeptic.findings.internal.annotation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SqliteAnnotationVersionsTest {

    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void theFindingsVersionMovesWithEveryChangeTheHistoryTriggersRecord() {
        Supplier<String> version = SqliteAnnotationVersions.findings(db.dataSource());
        String before = version.get();
        assertThat(version.get()).as("stable while nothing changes").isEqualTo(before);
        History.seed(db.dataSource(), seeded -> seeded.sql("""
                        INSERT INTO finding (key, pr_number, letter, current_severity, title, origin, status)
                        VALUES ('01JF0000000000000000000001', 1, 'W', 'WARNING', 't', 'FILE', 'OPEN')
                        """).update());
        String after = version.get();

        assertThat(after).isNotEqualTo(before);
        assertThat(version.get()).isEqualTo(after);
    }
}
