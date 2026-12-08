package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A-3: the pinned commits of the code endpoints, without reading every PR's history on every request. */
class PrHeadsTest {

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");

    /** Counts the history reads. */
    private static final class Counting implements PrSnapshots {
        final InMemoryPrSnapshots store = new InMemoryPrSnapshots();
        int histories;

        @Override
        public void save(PrSnapshot snapshot) {
            store.save(snapshot);
        }

        @Override
        public Optional<PrSnapshot> latest(PrNumber pr) {
            return store.latest(pr);
        }

        @Override
        public Optional<PrSnapshot> at(PrNumber pr, CommitSha head) {
            return store.at(pr, head);
        }

        @Override
        public List<PrSnapshot> history(PrNumber pr) {
            histories++;
            return store.history(pr);
        }

        @Override
        public List<PrNumber> list() {
            return store.list();
        }
    }

    @Test
    void aPinnedCommitIsFoundWithoutReadingTheHistoryAgain() {
        Counting snapshots = new Counting();
        snapshots.save(snapshot(1, "head", SYNCED));
        snapshots.save(snapshot(2, "head2", SYNCED));
        PrHeads heads = new PrHeads(snapshots);

        assertThat(heads.isPinned(sha("head"))).isTrue();
        int afterFirst = snapshots.histories;
        for (int i = 0; i < 10; i++) {
            assertThat(heads.isPinned(sha("head"))).isTrue();
            assertThat(heads.isPinned(sha("base"))).as("a merge-base").isTrue();
            assertThat(heads.isPinned(sha("head2"))).isTrue();
        }
        assertThat(snapshots.histories).isEqualTo(afterFirst);
    }

    @Test
    void aCommitNoSnapshotPinnedIsRefusedAndOneSyncedLaterIsFound() {
        Counting snapshots = new Counting();
        snapshots.save(snapshot(1, "head", SYNCED));
        PrHeads heads = new PrHeads(snapshots);

        assertThat(heads.isPinned(sha("head2"))).isFalse();
        snapshots.save(snapshot(1, "head2", SYNCED.plusSeconds(60)));
        assertThat(heads.isPinned(sha("head2"))).isTrue();
        assertThat(heads.isPinned(sha("other"))).isFalse();
    }
}
