package dev.joao.skeptic.index.internal.extract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ResolutionStatsTest {

    @Test
    void strictRateCountsUnresolvedCallsAsOwnUnlessTheReceiverIsAKnownLibraryType() {
        ResolutionStats stats = new ResolutionStats();
        for (int i = 0; i < 6; i++) {
            stats.resolved(true);
        }
        stats.resolved(false);
        stats.resolved(false);
        stats.unresolved("io.app", false);
        stats.unresolved(ResolutionStats.UNKNOWN_RECEIVER, false);
        stats.unresolved("java.lang", true);
        stats.unresolved("java.lang", true);

        // 6 resolved own of 6 + 4 unresolved - 2 provably library
        assertThat(stats.strictRate()).isEqualTo(6.0 / 8);
        assertThat(stats.callSites()).isEqualTo(12);
        assertThat(stats.resolvedCallSites()).isEqualTo(8);
        assertThat(stats.unresolvedCallSites()).isEqualTo(4);
        assertThat(stats.unresolvedByPackage())
                .containsExactlyInAnyOrderEntriesOf(Map.of("io.app", 1, "(unknown)", 1, "java.lang", 2));
    }

    @Test
    void aCommitWithoutOwnCallsResolvesFully() {
        ResolutionStats stats = new ResolutionStats();
        assertThat(stats.strictRate()).isEqualTo(1.0);
        stats.resolved(false);
        stats.unresolved("java.util", true);
        assertThat(stats.strictRate()).isEqualTo(1.0);
        stats.unresolved("(unknown)", false);
        assertThat(stats.strictRate()).isZero();
    }
}
