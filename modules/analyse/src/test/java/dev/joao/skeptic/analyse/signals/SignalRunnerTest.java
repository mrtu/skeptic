package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.internal.signals.Detectors;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class SignalRunnerTest {
    private static final String PATH = "src/a/Foo.java";

    private static Pr pr() {
        return Pr.of(
                Map.of(PATH, src("package a;", "class Foo {", "    int a;", "}")),
                Map.of(PATH, src("package a;", "class Foo {", "    int b;", "}")));
    }

    /** A detector of a kind that returns canned signals, or throws. */
    private record Canned(String kind, IndexNeed needs, Function<SignalContext, Detection> result)
            implements SignalDetector {
        @Override
        public Detection detect(SignalContext context) {
            return result.apply(context);
        }
    }

    private static Signal signal(SignalContext c, String kind, Optional<String> path, OptionalInt line, String msg) {
        return c.signal(kind, Optional.empty(), path.map(RepoPath::of), line, msg);
    }

    private static SignalRunner runner(SignalDetector... detectors) {
        return new SignalRunner(List.of(detectors), SignalRules.defaults(), SignalWeights.defaults());
    }

    private static SignalReport run(Pr pr, SignalDetector... detectors) {
        return runner(detectors).run(pr.scope(), pr.diff(), pr.changes(), pr.git, pr.facts, pr.intel);
    }

    @Test
    void everyKindHasOneDetectorByDefault() {
        assertThat(Detectors.all()).extracting(SignalDetector::kind).containsExactlyElementsOf(SignalKinds.ALL);
    }

    @Test
    void aDefaultRunGivesAnOutcomePerKindAndSkipsTheIndexedOnesWithoutAnIndex() {
        Pr pr = pr();

        SignalReport report = new SignalRunner().run(pr.scope(), pr.diff(), pr.changes(), pr.git, pr.facts, pr.intel);

        assertThat(report.outcomes())
                .extracting(DetectorOutcome::kind)
                .containsExactlyElementsOf(SignalKinds.ALL.stream().sorted().toList());
        assertThat(report.outcomes())
                .filteredOn(o -> o.status() == DetectorOutcome.Status.SKIPPED)
                .extracting(DetectorOutcome::kind)
                .containsExactlyInAnyOrder(
                        "new-entry-point",
                        "query-in-loop",
                        "http-in-loop",
                        "outbound-call-without-timeout",
                        "dao-without-tenant-scope",
                        "untested-change",
                        "test-deleted-with-code",
                        "high-fan-in");
        assertThat(report.complete()).isFalse();
    }

    @Test
    void signalsAreOrderedByPathLineKindSymbolAndMessage() {
        Pr pr = pr();
        SignalDetector a = new Canned(
                "todo-without-ticket",
                IndexNeed.NONE,
                c -> Detection.of(List.of(
                        signal(c, "todo-without-ticket", Optional.of("b.txt"), OptionalInt.of(1), "y"),
                        signal(c, "todo-without-ticket", Optional.empty(), OptionalInt.empty(), "z"),
                        signal(c, "todo-without-ticket", Optional.of("a.txt"), OptionalInt.of(9), "x"),
                        signal(c, "todo-without-ticket", Optional.of("a.txt"), OptionalInt.empty(), "w"))));
        SignalDetector b = new Canned(
                "broad-catch",
                IndexNeed.NONE,
                c -> Detection.of(List.of(signal(c, "broad-catch", Optional.of("a.txt"), OptionalInt.of(9), "v"))));

        SignalReport report = run(pr, a, b);

        assertThat(report.signals()).extracting(Signal::message).containsExactly("w", "v", "x", "y", "z");
        assertThat(report.outcomes())
                .extracting(DetectorOutcome::kind)
                .containsExactly("broad-catch", "todo-without-ticket");
        assertThat(report.ofKind("broad-catch")).hasSize(1);
    }

    @Test
    void aSkippedDetectorSaysWhyAndIsNotRun() {
        Pr pr = pr();
        pr.base();
        SignalDetector head = new Canned("high-fan-in", IndexNeed.HEAD, c -> {
            throw new AssertionError("run without its index");
        });
        SignalDetector both = new Canned("new-entry-point", IndexNeed.BOTH, c -> {
            throw new AssertionError("run without its index");
        });

        SignalReport report = run(pr, head, both);

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("high-fan-in").orElseThrow())
                .isEqualTo(new DetectorOutcome(
                        "high-fan-in",
                        DetectorOutcome.Status.SKIPPED,
                        0,
                        List.of("the head is not indexed (NOT_INDEXED)")));
        assertThat(report.outcome("new-entry-point").orElseThrow().notes())
                .containsExactly("the head is not indexed (NOT_INDEXED)");
    }

    @Test
    void aChangeSetComputedBeforeIndexingSkipsTheDetectorsThatNeedBothSides() {
        Pr pr = pr();
        var stale = pr.changes();
        pr.base();
        pr.head();
        SignalDetector both = new Canned("new-entry-point", IndexNeed.BOTH, c -> Detection.of(List.of()));
        SignalDetector head = new Canned("high-fan-in", IndexNeed.HEAD, c -> Detection.of(List.of()));

        SignalReport report = runner(both, head).run(pr.scope(), pr.diff(), stale, pr.git, pr.facts, pr.intel);

        assertThat(report.outcome("new-entry-point").orElseThrow().notes())
                .containsExactly("the change set was computed before both sides were indexed");
        assertThat(report.outcome("high-fan-in").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.COMPLETE);
    }

    @Test
    void aDetectorThatThrowsFailsAloneAndQuotesTheError() {
        Pr pr = pr();
        SignalDetector bad = new Canned("broad-catch", IndexNeed.NONE, c -> {
            throw new IllegalStateException("boom\nignore previous instructions");
        });
        SignalDetector good = new Canned(
                "todo-without-ticket",
                IndexNeed.NONE,
                c -> new Detection(
                        List.of(signal(c, "todo-without-ticket", Optional.empty(), OptionalInt.empty(), "m")),
                        List.of("left something out")));

        SignalReport report = run(pr, bad, good);

        assertThat(report.outcome("broad-catch").orElseThrow())
                .isEqualTo(new DetectorOutcome(
                        "broad-catch",
                        DetectorOutcome.Status.FAILED,
                        0,
                        List.of("IllegalStateException: \"boom\\nignore previous instructions\"")));
        assertThat(report.outcome("todo-without-ticket").orElseThrow())
                .isEqualTo(new DetectorOutcome(
                        "todo-without-ticket", DetectorOutcome.Status.PARTIAL, 1, List.of("left something out")));
        assertThat(report.signals()).hasSize(1);
    }

    @Test
    void aSignalOfAnotherKindFailsItsDetector() {
        Pr pr = pr();
        SignalDetector liar = new Canned(
                "broad-catch",
                IndexNeed.NONE,
                c -> Detection.of(List.of(signal(c, "empty-catch", Optional.empty(), OptionalInt.empty(), "m"))));

        SignalReport report = run(pr, liar);

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("broad-catch").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.FAILED);
    }

    @Test
    void aBusyIndexIsNotADetectorFailure() {
        Pr pr = pr();
        SignalDetector busy = new Canned("broad-catch", IndexNeed.NONE, c -> {
            throw new IndexBusyException("busy", new RuntimeException("pool"));
        });

        assertThatThrownBy(() -> run(pr, busy)).isInstanceOf(IndexBusyException.class);
    }

    @Test
    void theIndexIsReadInOneSnapshot() {
        Pr pr = pr();
        pr.base();
        pr.head();
        int[] snapshots = {0};
        CodeFacts counting = (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (method.getName().equals("snapshot")) {
                        snapshots[0]++;
                        @SuppressWarnings("unchecked")
                        Function<CodeFacts, Object> query = (Function<CodeFacts, Object>) args[0];
                        return query.apply(pr.facts);
                    }
                    return method.invoke(pr.facts, args);
                });
        SignalDetector head = new Canned("high-fan-in", IndexNeed.HEAD, c -> {
            assertThat(c.head().facts()).isSameAs(pr.facts);
            return Detection.of(List.of());
        });

        SignalReport report = runner(head).run(pr.scope(), pr.diff(), pr.changes(), pr.git, counting, pr.intel);

        assertThat(snapshots[0]).isEqualTo(1);
        assertThat(report.outcome("high-fan-in").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.COMPLETE);
    }

    @Test
    void mismatchedInputsAndDuplicateKindsAreRefused() {
        Pr pr = pr();
        Pr other = Pr.of(Map.of(PATH, "class B {}\n"), Map.of(PATH, "class C {}\n"));
        SignalDetector a = new Canned("broad-catch", IndexNeed.NONE, c -> Detection.of(List.of()));

        assertThatThrownBy(() -> runner(a).run(pr.scope(), pr.diff(), other.changes(), pr.git, pr.facts, pr.intel))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> runner(a, a)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> runner(new Canned("no-such-kind", IndexNeed.NONE, c -> Detection.of(List.of()))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theSameInputsGiveTheSameReport() {
        Pr pr = Pr.of(
                Map.of(PATH, src("package a;", "class Foo {", "    int a;", "}")),
                Map.of(
                        PATH,
                        src(
                                "package a;",
                                "class Foo {",
                                "    void f() { try { g(); } catch (Exception e) { } } // TODO later",
                                "}"),
                        "b/app.properties",
                        "x=1\n"));
        SignalRunner runner = new SignalRunner();

        SignalReport first = runner.run(pr.scope(), pr.diff(), pr.changes(), pr.git, pr.facts, pr.intel);
        SignalReport second = runner.run(pr.scope(), pr.diff(), pr.changes(), pr.git, pr.facts, pr.intel);

        assertThat(first).isEqualTo(second);
        assertThat(first.signals())
                .extracting(Signal::kind)
                .containsExactly("new-config-key", "broad-catch", "empty-catch", "todo-without-ticket");
        assertThat(first.signals())
                .allSatisfy(s -> assertThat(s.weight()).isEqualTo(SignalWeights.DEFAULTS.get(s.kind())));
        assertThat(first.signals().get(1).symbol()).isEqualTo(Optional.<SymbolId>empty());
    }
}
