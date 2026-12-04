package dev.joao.skeptic.analyse.facts;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.facts.*;
import dev.joao.skeptic.core.facts.*;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.*;
import dev.joao.skeptic.core.testing.MutableClock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FactsBuilderTest {

    @Test
    void assignsStableIds() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
        FactProvider provider = context -> List.of(
                new Fact("F0", FactKind.SIZE, FactSource.GIT, context.scope().head(), "File count", "{}"),
                new Fact("F0", FactKind.SIZE, FactSource.GIT, context.scope().head(), "Line count", "{}"));

        FactsBuilder builder = new FactsBuilder(List.of(provider), clock);

        FactsPack pack = builder.build(sampleContext());

        assertThat(pack.facts()).hasSize(2);
        assertThat(pack.facts().get(0).id()).isEqualTo("F1");
        assertThat(pack.facts().get(1).id()).isEqualTo("F2");
    }

    @Test
    void combinesMultipleProviders() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
        FactProvider provider1 = context -> List.of(
                new Fact("F0", FactKind.SIZE, FactSource.GIT, context.scope().head(), "Size", "{}"));
        FactProvider provider2 = context -> List.of(new Fact(
                "F0", FactKind.CI_CHECK, FactSource.SNAPSHOT, context.scope().head(), "CI", "{}"));

        FactsBuilder builder = new FactsBuilder(List.of(provider1, provider2), clock);

        FactsPack pack = builder.build(sampleContext());

        assertThat(pack.facts()).hasSize(2);
        assertThat(pack.facts().get(0).kind()).isEqualTo(FactKind.SIZE);
        assertThat(pack.facts().get(1).kind()).isEqualTo(FactKind.CI_CHECK);
    }

    @Test
    void recordsMetadata() {
        Instant now = Instant.parse("2026-12-04T10:00:00Z");
        MutableClock clock = new MutableClock(now);
        FactsBuilder builder = new FactsBuilder(List.of(), clock);

        FactsPack pack = builder.build(sampleContext());

        assertThat(pack.pr()).isEqualTo(new PrNumber(101));
        assertThat(pack.head()).isEqualTo(new CommitSha("a".repeat(40)));
        assertThat(pack.mergeBase()).isEqualTo(new CommitSha("b".repeat(40)));
        assertThat(pack.generatedAt()).isEqualTo(now);
    }

    private FactContext sampleContext() {
        CommitSha head = new CommitSha("a".repeat(40));
        CommitSha base = new CommitSha("b".repeat(40));
        ReviewScope scope =
                new ReviewScope(JobId.of("01ARZ3NDEKTSV4RRFFQ69G5FAV"), new PrNumber(101), base, head, Set.of());

        PrContext prContext = new PrContext(
                new PrNumber(101),
                "Test PR",
                "author",
                "body",
                "OPEN",
                "master",
                base,
                List.of(),
                List.of(),
                List.of(),
                List.of());

        PrSnapshot snapshot = new PrSnapshot(
                new PrNumber(101),
                "Test PR",
                "author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                base,
                base,
                Instant.parse("2026-12-04T10:00:00Z"),
                prContext);

        PrDiff diff = new PrDiff(base, head, List.of());

        return new FactContext(scope, snapshot, diff);
    }
}
