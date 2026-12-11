package dev.joao.skeptic.analyse.signals;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.AppliedMigrationEditedDetector;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class AppliedMigrationEditedDetectorTest {
    private static final String V1 = "db/migration/V1__create.sql";
    private static final String SQL = "create table a (id int);\ncreate index i on a (id);\n";

    private static List<Signal> signals(Map<String, String> base, Map<String, String> head) {
        return Pr.of(base, head).signals(new AppliedMigrationEditedDetector());
    }

    @Test
    void anEditedMigrationOfTheMergeBaseIsASignal() {
        List<Signal> signals = signals(Map.of(V1, SQL), Map.of(V1, SQL.replace("create index", "create unique index")));

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("applied-migration-edited");
            assertThat(s.path()).contains(RepoPath.of(V1));
            assertThat(s.line()).isEqualTo(OptionalInt.of(2));
            assertThat(s.message()).contains("\"db/migration/V1__create.sql\"").contains("is edited");
        });
    }

    @Test
    void aDeletedMigrationIsASignalWithoutALine() {
        assertThat(signals(Map.of(V1, SQL, "x.txt", "x\n"), Map.of("x.txt", "x\n")))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.line()).isEmpty();
                    assertThat(s.message()).contains("is deleted");
                });
    }

    @Test
    void anAddedMigrationIsNotASignal() {
        assertThat(signals(Map.of(V1, SQL), Map.of(V1, SQL, "db/migration/V2__more.sql", SQL)))
                .isEmpty();
    }

    @Test
    void aRepeatableMigrationOrAnotherSqlFileIsNotASignal() {
        assertThat(signals(
                        Map.of("db/migration/R__views.sql", SQL, "db/q.sql", SQL),
                        Map.of("db/migration/R__views.sql", SQL + "x;\n", "db/q.sql", SQL + "x;\n")))
                .isEmpty();
    }
}
