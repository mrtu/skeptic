package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Behaviour every {@link PrSnapshots} must have. */
public abstract class PrSnapshotsContract {
    private static final PrNumber PR = PrNumber.of(101);

    /** An empty store. */
    protected abstract PrSnapshots create();

    static CommitSha sha(char c) {
        return CommitSha.of(String.valueOf(c).repeat(40));
    }

    static PrSnapshot snapshot(PrNumber pr, char head, String syncedAt, String title) {
        var context = new dev.joao.skeptic.core.pr.PrContext(
                pr,
                title,
                "octocat",
                "PR body",
                "open",
                "master",
                sha('0'),
                List.of(PrNumber.of(100)),
                List.of("ENG-1"),
                List.of(),
                List.of());
        return new PrSnapshot(
                pr,
                title,
                "octocat",
                "https://github.com/example/netspring/pull/" + pr,
                "master",
                sha(head),
                sha('0'),
                sha('9'),
                Instant.parse(syncedAt),
                context);
    }

    @Test
    void emptyStoreHasNothing() {
        PrSnapshots store = create();
        assertThat(store.latest(PR)).isEmpty();
        assertThat(store.history(PR)).isEmpty();
    }

    @Test
    void roundTripsEveryField() {
        PrSnapshots store = create();
        PrSnapshot s = snapshot(PR, 'a', "2026-01-01T10:00:00Z", "First");
        store.save(s);
        assertThat(store.at(PR, sha('a'))).contains(s);
    }

    @Test
    void latestIsTheMostRecentlySynced() {
        PrSnapshots store = create();
        store.save(snapshot(PR, 'b', "2026-01-02T10:00:00Z", "Second"));
        store.save(snapshot(PR, 'a', "2026-01-01T10:00:00Z", "First"));
        store.save(snapshot(PrNumber.of(102), 'c', "2026-01-03T10:00:00Z", "Other"));
        assertThat(store.latest(PR).map(PrSnapshot::title)).contains("Second");
        assertThat(store.history(PR)).extracting(PrSnapshot::title).containsExactly("Second", "First");
    }

    @Test
    void savingTheSameHeadReplacesIt() {
        PrSnapshots store = create();
        store.save(snapshot(PR, 'a', "2026-01-01T10:00:00Z", "Old title"));
        store.save(snapshot(PR, 'a', "2026-01-01T11:00:00Z", "New title"));
        assertThat(store.history(PR)).extracting(PrSnapshot::title).containsExactly("New title");
    }
}
