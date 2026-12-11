package dev.joao.skeptic.findings;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import java.util.EnumSet;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wave UXb review, U7-6: the queue counted each PR's findings by loading every finding with its anchors and flow,
 * about 930 queries for 30 PRs on each refetch. The counts are one grouped query over every PR.
 */
class FindingCountsTest {
    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final JdbcClient jdbc = JdbcClient.create(db.dataSource());
    private int keys;

    @AfterEach
    void close() {
        db.close();
    }

    private void finding(int pr, Severity severity, FindingStatus status) {
        keys++;
        History.seed(
                db.dataSource(),
                seeded -> seeded.sql("""
                        INSERT INTO finding (key, pr_number, letter, current_severity, title, origin, status)
                        VALUES (?, ?, ?, ?, ?, 'FILE', ?)
                        """)
                        .params(
                                "01J0000000000000000000" + String.format("%04d", keys),
                                pr,
                                "W",
                                severity.name(),
                                "t",
                                status.name())
                        .update());
    }

    @Test
    void openAndRegressedFindingsAreCountedPerPrAndSeverity() {
        finding(1, Severity.BLOCKER, FindingStatus.OPEN);
        finding(1, Severity.WARNING, FindingStatus.OPEN);
        finding(1, Severity.WARNING, FindingStatus.REGRESSED);
        finding(1, Severity.WARNING, FindingStatus.VOIDED);
        finding(1, Severity.NIT, FindingStatus.FIXED);
        finding(2, Severity.SUGGESTION, FindingStatus.OPEN);
        finding(3, Severity.NIT, FindingStatus.DRAFT);

        Map<PrNumber, Map<Severity, Integer>> counts = FindingsModule.findingCounts(db.dataSource())
                .byPrAndSeverity(EnumSet.of(FindingStatus.OPEN, FindingStatus.REGRESSED));

        assertThat(counts)
                .containsOnlyKeys(PrNumber.of(1), PrNumber.of(2))
                .containsEntry(PrNumber.of(1), Map.of(Severity.BLOCKER, 1, Severity.WARNING, 2))
                .containsEntry(PrNumber.of(2), Map.of(Severity.SUGGESTION, 1));
    }

    @Test
    void noStatusCountsNothing() {
        finding(1, Severity.BLOCKER, FindingStatus.OPEN);

        assertThat(FindingsModule.findingCounts(db.dataSource()).byPrAndSeverity(EnumSet.noneOf(FindingStatus.class)))
                .isEmpty();
    }
}
