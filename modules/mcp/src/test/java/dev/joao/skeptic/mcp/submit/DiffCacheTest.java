package dev.joao.skeptic.mcp.submit;

import static dev.joao.skeptic.mcp.submit.SubmitFixture.out;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.internal.submit.DiffCache;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/** The PR diff is computed once per (base, head) for all submission calls (wave 2b review, MCP-2 M1). */
class DiffCacheTest {
    private final SubmitFixture f = new SubmitFixture();
    private final ToolRegistry registry = f.registry(true);

    private long diffCalls() {
        return f.git.calls.stream().filter("diff"::equals).count();
    }

    @Test
    void manyAnchoredSubmissionsDiffThePrOnce() {
        for (int i = 1; i <= 5; i++) {
            ObjectNode args = f.finding().put("id", "101-W" + i);
            assertThat(out(registry.call(f.scope, "submit_finding", args))
                            .path("status")
                            .asString())
                    .isEqualTo("accepted");
        }
        ObjectNode hint = f.mapper.createObjectNode().put("kind", "risk").put("text", "x");
        hint.set("anchor", f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;", "related"));
        assertThat(out(registry.call(f.scope, "submit_hint", hint))
                        .path("status")
                        .asString())
                .isEqualTo("accepted");
        ObjectNode learn = f.mapper.createObjectNode().put("module", "polymon").put("question", "q");
        learn.putArray("files").add("src/Old.java");
        registry.call(f.scope, "overlay_learn", learn);

        assertThat(diffCalls()).isEqualTo(1);
    }

    @Test
    void anotherHeadIsDiffedSeparately() {
        ReviewScope other = new ReviewScope(
                f.scope.job(), f.scope.pr(), f.inner.sha("base"), f.inner.sha("base"), f.scope.previousIds());
        ObjectNode args = f.finding().put("introduced", "pre-existing");
        args.withArray("anchors").removeAll().add(f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;", "primary"));
        args.withArray("flow").removeAll();

        registry.call(f.scope, "submit_finding", args);
        registry.call(other, "submit_finding", args);
        registry.call(f.scope, "submit_finding", args);

        assertThat(diffCalls()).isEqualTo(2);
    }

    @Test
    void aFailedDiffIsNotCached() {
        AtomicInteger calls = new AtomicInteger();
        PrDiff good = f.inner.diff(f.scope.base(), f.scope.head());
        DiffSource flaky = (b, h) -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalArgumentException("not yet fetched");
            }
            return good;
        };
        DiffCache cache = new DiffCache(flaky);

        assertThatThrownBy(() -> cache.diff(f.scope.base(), f.scope.head()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(cache.diff(f.scope.base(), f.scope.head())).isSameAs(good);
        assertThat(cache.diff(f.scope.base(), f.scope.head())).isSameAs(good);
        assertThat(calls).hasValue(2);
    }

    @Test
    void theLeastRecentlyUsedEntryIsEvicted() {
        AtomicInteger calls = new AtomicInteger();
        PrDiff good = f.inner.diff(f.scope.base(), f.scope.head());
        DiffCache cache = new DiffCache(
                (b, h) -> {
                    calls.incrementAndGet();
                    return good;
                },
                2);
        CommitSha a = CommitSha.of("a".repeat(40));
        CommitSha b = CommitSha.of("b".repeat(40));
        CommitSha c = CommitSha.of("c".repeat(40));

        cache.diff(a, a);
        cache.diff(b, b);
        cache.diff(a, a); // a is now the most recent
        cache.diff(c, c); // evicts b
        cache.diff(a, a);
        assertThat(calls).hasValue(3);
        cache.diff(b, b);
        assertThat(calls).hasValue(4);
    }

    @Test
    void concurrentCallsForOneKeyComputeOnceAndOtherKeysDoNotWait() throws Exception {
        PrDiff good = f.inner.diff(f.scope.base(), f.scope.head());
        CommitSha slow = CommitSha.of("a".repeat(40));
        CommitSha fast = CommitSha.of("b".repeat(40));
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger slowCalls = new AtomicInteger();
        DiffCache cache = new DiffCache((b, h) -> {
            if (h.equals(slow)) {
                slowCalls.incrementAndGet();
                slowStarted.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("never released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return good;
        });

        CompletableFuture<PrDiff> first = CompletableFuture.supplyAsync(() -> cache.diff(slow, slow));
        assertThat(slowStarted.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<PrDiff> second = CompletableFuture.supplyAsync(() -> cache.diff(slow, slow));

        // Another key is served while the slow one is still computing
        assertThat(cache.diff(fast, fast)).isSameAs(good);
        assertThat(first).isNotDone();

        release.countDown();
        assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                .containsOnly(good);
        assertThat(slowCalls).hasValue(1);
    }

    @Test
    void registriesDoNotShareACache() {
        ToolRegistry second = new ToolRegistryImpl();
        SubmitTools.register(second, f.submissions, f.proposals, f.git, f.git, f.mapper);

        registry.call(f.scope, "submit_finding", f.finding());
        second.call(f.scope, "submit_finding", f.finding().put("id", "101-W3"));

        assertThat(diffCalls()).isEqualTo(2);
    }
}
