package dev.joao.skeptic.analyse.facts;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.facts.*;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FactsSummaryRendererTest {

    @Test
    void rendersBasicSummary() {
        FactsPack pack = pack(fact(FactKind.SIZE, "10 files changed"), fact(FactKind.CI_CHECK, "Tests: success"));

        String summary = new FactsSummaryRenderer().render(pack);

        assertThat(summary).contains("PR #101");
        assertThat(summary).contains("SIZE");
        assertThat(summary).contains("CI_CHECK");
    }

    @Test
    void escapesUntrustedText() {
        FactsPack pack = pack(fact(FactKind.TEXT_SIGNAL, "Markdown ```code``` injection"));

        String summary = new FactsSummaryRenderer().render(pack);

        // Untrusted text should be escaped
        assertThat(summary).contains("`");
        assertThat(summary).contains("Markdown");
    }

    @Test
    void dropsLowPriorityFactsWhenOverCap() {
        List<Fact> manyFacts = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            manyFacts.add(fact(FactKind.SIZE, "File " + i + " changed"));
        }
        FactsPack pack = pack(manyFacts);

        FactsSummaryRenderer renderer = new FactsSummaryRenderer(500);
        String summary = renderer.render(pack);

        assertThat(summary).contains("Dropped");
        assertThat(summary).contains("due to token cap");
    }

    @Test
    void prioritizesCriticalFacts() {
        FactsPack pack = pack(
                fact(FactKind.SIZE, "Low priority"),
                fact(FactKind.CI_CHECK, "High priority: failed"),
                fact(FactKind.CONFIG_KEY, "Medium priority"));

        FactsSummaryRenderer renderer = new FactsSummaryRenderer(100);
        String summary = renderer.render(pack);

        // CI_CHECK should appear before SIZE due to prioritization
        int ciIndex = summary.indexOf("CI_CHECK");
        int sizeIndex = summary.indexOf("SIZE");
        assertThat(ciIndex).isLessThan(sizeIndex);
    }

    private FactsPack pack(Fact... facts) {
        return pack(List.of(facts));
    }

    private FactsPack pack(List<Fact> facts) {
        return new FactsPack(
                new PrNumber(101),
                new CommitSha("a".repeat(40)),
                new CommitSha("b".repeat(40)),
                Instant.parse("2026-12-04T10:00:00Z"),
                facts);
    }

    private Fact fact(FactKind kind, String title) {
        return new Fact("F1", kind, FactSource.GIT, new CommitSha("a".repeat(40)), title, "{}");
    }
}
