package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Behaviour every {@link RebaseVerdicts} must have (UX §3.1). */
public abstract class RebaseVerdictsContract {
    private static final PrNumber PR = PrNumber.of(101);

    /** An empty store. */
    protected abstract RebaseVerdicts create();

    static CommitSha sha(char c) {
        return CommitSha.of(String.valueOf(c).repeat(40));
    }

    static RebaseRecord verdict(PrNumber pr, char from, char to, RebaseResult result, String at) {
        return new RebaseRecord(pr, sha(from), sha(to), result, Instant.parse(at));
    }

    @Test
    void emptyStoreHasNoVerdict() {
        assertThat(create().forHead(PR, sha('b'))).isEmpty();
    }

    @Test
    void roundTripsEveryResult() {
        RebaseVerdicts store = create();
        char to = 'b';
        for (RebaseResult result : RebaseResult.values()) {
            RebaseRecord r = verdict(PR, 'a', to, result, "2026-12-10T10:00:00Z");
            store.record(r);
            assertThat(store.forHead(PR, sha(to))).contains(r);
            to++;
        }
    }

    @Test
    void answersOnlyForTheGivenPrAndHead() {
        RebaseVerdicts store = create();
        store.record(verdict(PR, 'a', 'b', RebaseResult.REBASE_ONLY, "2026-12-10T10:00:00Z"));
        store.record(verdict(PrNumber.of(102), 'a', 'c', RebaseResult.SUBSTANTIVE, "2026-12-10T10:00:00Z"));
        assertThat(store.forHead(PR, sha('a'))).isEmpty();
        assertThat(store.forHead(PR, sha('c'))).isEmpty();
        assertThat(store.forHead(PrNumber.of(102), sha('b'))).isEmpty();
    }

    @Test
    void recordingTheSamePairAgainReplacesIt() {
        RebaseVerdicts store = create();
        store.record(verdict(PR, 'a', 'b', RebaseResult.UNREACHABLE, "2026-12-10T10:00:00Z"));
        RebaseRecord again = verdict(PR, 'a', 'b', RebaseResult.REBASE_ONLY, "2026-12-10T11:00:00Z");
        store.record(again);
        assertThat(store.forHead(PR, sha('b'))).contains(again);
    }

    @Test
    void aPairAnswersItsOwnVerdictBehindANewerOneAgainstAnotherHead() {
        // UXC-1: REBASE_ONLY for (A -> C), then a sync with another old head records (B -> C)
        RebaseVerdicts store = create();
        RebaseRecord wanted = verdict(PR, 'a', 'c', RebaseResult.REBASE_ONLY, "2026-12-10T10:00:00Z");
        store.record(wanted);
        store.record(verdict(PR, 'b', 'c', RebaseResult.SUBSTANTIVE, "2026-12-10T11:00:00Z"));

        assertThat(store.forPair(PR, sha('a'), sha('c'))).contains(wanted);
        assertThat(store.forPair(PR, sha('b'), sha('c')).map(RebaseRecord::result))
                .contains(RebaseResult.SUBSTANTIVE);
        assertThat(store.forPair(PR, sha('d'), sha('c'))).isEmpty();
        assertThat(store.forPair(PR, sha('c'), sha('a'))).isEmpty();
        assertThat(store.forPair(PrNumber.of(102), sha('a'), sha('c'))).isEmpty();
    }

    @Test
    void theBaseTheCheckComparedFromRoundTrips() {
        // UX1-7
        RebaseVerdicts store = create();
        RebaseRecord withBase = new RebaseRecord(
                PR,
                sha('a'),
                sha('b'),
                RebaseResult.REBASE_ONLY,
                Instant.parse("2026-12-10T10:00:00Z"),
                java.util.Optional.of(sha('e')));
        store.record(withBase);
        RebaseRecord without = verdict(PR, 'c', 'd', RebaseResult.SUBSTANTIVE, "2026-12-10T10:00:00Z");
        store.record(without);

        assertThat(store.forPair(PR, sha('a'), sha('b'))).contains(withBase);
        assertThat(store.forHead(PR, sha('b')).flatMap(RebaseRecord::fromBase)).contains(sha('e'));
        assertThat(store.forPair(PR, sha('c'), sha('d'))).contains(without);
        assertThat(without.fromBase()).isEmpty();
    }

    @Test
    void aPairRecordedAgainAnswersTheNewerVerdict() {
        RebaseVerdicts store = create();
        store.record(verdict(PR, 'a', 'b', RebaseResult.UNREACHABLE, "2026-12-10T10:00:00Z"));
        RebaseRecord again = verdict(PR, 'a', 'b', RebaseResult.REBASE_ONLY, "2026-12-10T11:00:00Z");
        store.record(again);
        assertThat(store.forPair(PR, sha('a'), sha('b'))).contains(again);
    }

    @Test
    void theNewestVerdictForAHeadWins() {
        RebaseVerdicts store = create();
        RebaseRecord newer = verdict(PR, 'c', 'd', RebaseResult.REBASE_ONLY, "2026-12-10T12:00:00Z");
        store.record(newer);
        store.record(verdict(PR, 'a', 'd', RebaseResult.SUBSTANTIVE, "2026-12-10T10:00:00Z"));
        assertThat(store.forHead(PR, sha('d'))).contains(newer);
    }
}
