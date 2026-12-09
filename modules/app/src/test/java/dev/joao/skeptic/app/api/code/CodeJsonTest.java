package dev.joao.skeptic.app.api.code;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.code.CodeJson.IndexStateJson;
import dev.joao.skeptic.app.api.code.CodeJson.State;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The index state every code answer carries. */
class CodeJsonTest {

    private static final CommitSha COMMIT = CommitSha.of("c".repeat(40));

    @Test
    void eachIndexStatusHasItsState() {
        assertThat(IndexStateJson.of(COMMIT, Optional.empty()).state()).isEqualTo(State.NOT_INDEXED);
        for (IndexStatus.State state : IndexStatus.State.values()) {
            IndexStateJson json = IndexStateJson.of(COMMIT, Optional.of(status(state, 0.5, Map.of())));
            assertThat(json.state().name()).isEqualTo(state.name());
            assertThat(json.ready()).isEqualTo(state == IndexStatus.State.READY);
            assertThat(json.commit()).isEqualTo(COMMIT.hex());
            assertThat(json.files()).contains(3);
            assertThat(json.resolutionRate()).contains(0.5);
        }
        assertThat(IndexStateJson.of(COMMIT, Optional.empty()).ready()).isFalse();
    }

    @Test
    void theTenPackagesWithTheMostUnresolvedCallsAreListedMostFirst() {
        Map<String, Integer> unresolved = new HashMap<>();
        for (int i = 1; i <= 12; i++) {
            unresolved.put("p" + i, i);
        }
        unresolved.put("a12", 12);

        Map<String, Integer> listed = IndexStateJson.of(
                        COMMIT, Optional.of(status(IndexStatus.State.READY, 1, unresolved)))
                .unresolvedTypes()
                .orElseThrow();

        assertThat(listed).hasSize(CodeJson.UNRESOLVED_PACKAGES);
        assertThat(List.copyOf(listed.keySet()))
                .containsExactly("a12", "p12", "p11", "p10", "p9", "p8", "p7", "p6", "p5", "p4");
    }

    @Test
    void aResolutionRateOutsideZeroToOneIsClamped() {
        assertThat(IndexStateJson.of(COMMIT, Optional.of(status(IndexStatus.State.READY, 1.5, Map.of())))
                        .resolutionRate())
                .contains(1.0);
        assertThat(IndexStateJson.of(COMMIT, Optional.of(status(IndexStatus.State.READY, -0.1, Map.of())))
                        .resolutionRate())
                .contains(0.0);
    }

    @Test
    void emptyReasonsNameTheThreeLargestUnresolvedPackages() {
        String reason = EmptyReasons.unresolved(
                new IndexStatus(COMMIT, IndexStatus.State.READY, 1, 0.5, Map.of("a", 1, "b", 5, "c", 5, "d", 2)));

        assertThat(reason)
                .isEqualTo(" 50.0% of call sites resolved at this commit, most unresolved under b (5), c (5),"
                        + " d (2).");
        assertThat(EmptyReasons.unresolved(new IndexStatus(COMMIT, IndexStatus.State.READY, 1, 1, Map.of())))
                .isEqualTo(" 100.0% of call sites resolved at this commit.");
        assertThat(EmptyReasons.of(Optional.empty()))
                .hasSize(5)
                .allSatisfy(r -> assertThat(r).doesNotContain("dead code is").isNotBlank());
    }

    private static IndexStatus status(IndexStatus.State state, double rate, Map<String, Integer> unresolved) {
        return new IndexStatus(COMMIT, state, 3, rate, unresolved);
    }
}
