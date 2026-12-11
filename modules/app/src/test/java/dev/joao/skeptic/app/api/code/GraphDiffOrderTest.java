package dev.joao.skeptic.app.api.code;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * Wave UXb review, test gap at {@code CodeIntelController.java:279} (F22-4): the whole-commit graph diff is asked of
 * the root instance first, so a call of the same pair in progress is waited for without holding a read connection,
 * and only then read in the snapshot. Removing that first call left every API test green.
 */
class GraphDiffOrderTest {

    static final CommitSha HEAD = CommitSha.of("1".repeat(40));
    static final CommitSha BASE = CommitSha.of("2".repeat(40));

    final List<String> calls = new CopyOnWriteArrayList<>();

    /** A code intelligence that records which instance each graph diff was asked of. */
    CodeIntel recording(String name) {
        return (CodeIntel) Proxy.newProxyInstance(
                CodeIntel.class.getClassLoader(), new Class<?>[] {CodeIntel.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "reading" -> {
                            return recording("snapshot");
                        }
                        case "graphDiff" -> {
                            calls.add(name + " " + (((Optional<?>) args[2]).isPresent() ? "symbol" : "all"));
                            return new GraphDiff(Set.of(), Set.of(), false, Set.of());
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        case "toString" -> {
                            return name;
                        }
                        default -> throw new AssertionError("not asked here: " + method.getName());
                    }
                });
    }

    CodeIntelController controller() {
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        PrNumber pr = PrNumber.of(7601);
        snapshots.save(new PrSnapshot(
                pr,
                "t",
                "a",
                "https://example/pull/7601",
                "master",
                HEAD,
                BASE,
                BASE,
                Instant.EPOCH,
                new PrContext(pr, "t", "a", "", "open", "master", BASE, List.of(), List.of(), List.of(), List.of())));
        return new CodeIntelController(
                new PrHeads(snapshots),
                recording("root"),
                new InMemoryCodeFacts(),
                new org.springframework.beans.factory.support.StaticListableBeanFactory()
                        .getBeanProvider(dev.joao.skeptic.core.overlay.OverlayQuery.class));
    }

    @Test
    void theWholeCommitDiffIsAskedOfTheRootInstanceBeforeTheSnapshot() {
        controller().graphDiff(HEAD.hex(), BASE.hex(), Optional.empty());

        assertThat(calls).containsExactly("root all", "snapshot all");
    }

    @Test
    void aSymbolsDiffIsReadInTheSnapshotOnly() {
        controller().graphDiff(HEAD.hex(), BASE.hex(), Optional.of("a.Service#run()"));

        assertThat(calls).containsExactly("snapshot symbol");
    }
}
