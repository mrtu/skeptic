package dev.joao.skeptic.analyse.signals;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.analyse.internal.signals.Detectors;
import dev.joao.skeptic.analyse.internal.signals.Quote;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Runs every signal detector over a PR (DESIGN §6.5). A detector whose index side is not ready is skipped and its
 * outcome says why, so a kind with no signal never reads as clean when it was not looked for. A detector that throws
 * is recorded as failed and the others still run. Deterministic: the same inputs give the same report, ordered as
 * {@link SignalReport} says.
 */
public final class SignalRunner {
    private static final Comparator<Signal> ORDER = Comparator.comparing(
                    (Signal s) -> s.path().map(RepoPath::value).orElse("￿"))
            .thenComparingInt(s -> s.line().orElse(0))
            .thenComparing(Signal::kind)
            .thenComparing(s -> s.symbol().map(SymbolId::value).orElse(""))
            .thenComparing(Signal::message);

    private final List<SignalDetector> detectors;
    private final SignalRules rules;
    private final SignalWeights weights;

    /** Every detector with the default rules and weights. */
    public SignalRunner() {
        this(SignalRules.defaults(), SignalWeights.defaults());
    }

    /** Every detector with the given rules and weights. */
    public SignalRunner(SignalRules rules, SignalWeights weights) {
        this(Detectors.all(), rules, weights);
    }

    /**
     * The given detectors, ordered by kind.
     *
     * @throws IllegalArgumentException when two detectors share a kind, or a kind has no weight
     */
    public SignalRunner(List<SignalDetector> detectors, SignalRules rules, SignalWeights weights) {
        Set<String> kinds = new HashSet<>();
        for (SignalDetector d : detectors) {
            if (!kinds.add(d.kind())) {
                throw new IllegalArgumentException("two detectors of kind " + d.kind());
            }
            weights.weight(d.kind());
        }
        this.detectors = detectors.stream()
                .sorted(Comparator.comparing(SignalDetector::kind))
                .toList();
        this.rules = rules;
        this.weights = weights;
    }

    /**
     * The signals of a PR. The index is read in one snapshot, and each side's readiness is taken from it, not from
     * the change set, which may have been computed earlier.
     *
     * @param scope the review. Its head must be the diff's head
     * @param diff the PR's three-dot diff
     * @param changes ANA-1's change set of the same diff
     * @param git the commits' files
     * @param facts the index
     * @param intel the call-graph queries over the index
     * @throws IllegalArgumentException when the scope, the diff and the change set are not of the same commits
     * @throws IndexBusyException when the index has no reader free in time
     */
    public SignalReport run(
            ReviewScope scope, PrDiff diff, ChangeSet changes, GitObjects git, CodeFacts facts, CodeIntel intel) {
        if (!scope.head().equals(diff.head())
                || !changes.head().equals(diff.head())
                || !changes.base().equals(diff.mergeBase())) {
            throw new IllegalArgumentException("the scope, the diff and the change set are not of the same commits");
        }
        return facts.snapshot(snapshot -> {
            CodeIntel reading = intel.reading(snapshot);
            IndexSide base = new IndexSide(
                    diff.mergeBase(), IndexAvailability.of(snapshot.status(diff.mergeBase())), snapshot, reading);
            IndexSide head =
                    new IndexSide(diff.head(), IndexAvailability.of(snapshot.status(diff.head())), snapshot, reading);
            SignalContext context = new SignalContext(scope, diff, changes, git, base, head, rules, weights);
            List<Signal> signals = new ArrayList<>();
            List<DetectorOutcome> outcomes = new ArrayList<>();
            for (SignalDetector detector : detectors) {
                Optional<String> skip = skipReason(detector.needs(), context);
                if (skip.isPresent()) {
                    outcomes.add(new DetectorOutcome(
                            detector.kind(), DetectorOutcome.Status.SKIPPED, 0, List.of(skip.get())));
                    continue;
                }
                Detection detection;
                try {
                    detection = detector.detect(context);
                    for (Signal s : detection.signals()) {
                        if (!s.kind().equals(detector.kind())) {
                            throw new IllegalStateException("a " + detector.kind() + " detector gave a " + s.kind());
                        }
                    }
                } catch (IndexBusyException e) {
                    throw e;
                } catch (RuntimeException e) {
                    outcomes.add(new DetectorOutcome(
                            detector.kind(),
                            DetectorOutcome.Status.FAILED,
                            0,
                            List.of(e.getClass().getSimpleName() + ": " + Quote.of(String.valueOf(e.getMessage())))));
                    continue;
                }
                signals.addAll(detection.signals());
                outcomes.add(new DetectorOutcome(
                        detector.kind(),
                        detection.notes().isEmpty() ? DetectorOutcome.Status.COMPLETE : DetectorOutcome.Status.PARTIAL,
                        detection.signals().size(),
                        detection.notes()));
            }
            signals.sort(ORDER);
            return new SignalReport(signals, outcomes);
        });
    }

    /** Why a detector can't run, empty when the index sides it needs are ready. */
    private static Optional<String> skipReason(IndexNeed need, SignalContext context) {
        if (need == IndexNeed.NONE) {
            return Optional.empty();
        }
        if (need == IndexNeed.BOTH && !context.base().ready()) {
            return Optional.of(
                    "the merge-base is not indexed (" + context.base().availability() + ")");
        }
        if (!context.head().ready()) {
            return Optional.of("the head is not indexed (" + context.head().availability() + ")");
        }
        if (need == IndexNeed.BOTH && !context.changes().symbolsAvailable()) {
            return Optional.of("the change set was computed before both sides were indexed");
        }
        return Optional.empty();
    }
}
