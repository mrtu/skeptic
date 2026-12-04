package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Contract for {@link FactsStore} implementations. */
public abstract class FactsStoreContract {
    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD1 = CommitSha.of("a".repeat(40));
    private static final CommitSha HEAD2 = CommitSha.of("b".repeat(40));
    private static final CommitSha BASE = CommitSha.of("c".repeat(40));

    protected abstract FactsStore store();

    protected FactsStore factsStore;

    @BeforeEach
    void setUp() {
        factsStore = store();
    }

    @Test
    void emptyWhenNoPacksStored() {
        assertThat(factsStore.latest(PR)).isEmpty();
        assertThat(factsStore.at(PR, HEAD1)).isEmpty();
    }

    @Test
    void storesAndRetrievesPack() {
        var pack = pack(PR, HEAD1, Instant.parse("2026-12-04T10:00:00Z"));
        factsStore.save(pack);

        assertThat(factsStore.at(PR, HEAD1)).hasValue(pack);
        assertThat(factsStore.latest(PR)).hasValue(pack);
    }

    @Test
    void latestReturnsMostRecentPack() {
        var older = pack(PR, HEAD1, Instant.parse("2026-12-04T10:00:00Z"));
        var newer = pack(PR, HEAD2, Instant.parse("2026-12-04T11:00:00Z"));

        factsStore.save(older);
        factsStore.save(newer);

        assertThat(factsStore.latest(PR)).hasValue(newer);
    }

    @Test
    void replacesPackForSameHead() {
        var first = pack(PR, HEAD1, Instant.parse("2026-12-04T10:00:00Z"));
        var replacement = pack(PR, HEAD1, Instant.parse("2026-12-04T11:00:00Z"));

        factsStore.save(first);
        factsStore.save(replacement);

        assertThat(factsStore.at(PR, HEAD1)).hasValue(replacement);
        assertThat(factsStore.latest(PR)).hasValue(replacement);
    }

    @Test
    void isolatesPacksByPr() {
        var pr1Pack = pack(PrNumber.of(101), HEAD1, Instant.parse("2026-12-04T10:00:00Z"));
        var pr2Pack = pack(PrNumber.of(102), HEAD1, Instant.parse("2026-12-04T10:00:00Z"));

        factsStore.save(pr1Pack);
        factsStore.save(pr2Pack);

        assertThat(factsStore.latest(PrNumber.of(101))).hasValue(pr1Pack);
        assertThat(factsStore.latest(PrNumber.of(102))).hasValue(pr2Pack);
    }

    private static FactsPack pack(PrNumber pr, CommitSha head, Instant generatedAt) {
        return new FactsPack(
                pr,
                head,
                BASE,
                generatedAt,
                List.of(new Fact("F1", FactKind.SIZE, FactSource.GIT, head, "Size fact", "{}")));
    }
}
