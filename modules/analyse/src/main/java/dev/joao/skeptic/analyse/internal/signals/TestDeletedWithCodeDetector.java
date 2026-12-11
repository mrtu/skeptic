package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.TestAnnotations;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@code test-deleted-with-code}: a test method the PR removes, that at the merge-base called code outside the tests
 * which the PR also changes or removes. Deleting the test of code being changed loses the check of that change, and
 * deleting it with the code may be a clean removal or may hide a regression. The calls are the merge-base index's
 * references inside the test's declaration, lambdas included. The signal names the test's merge-base file and has no
 * line. Needs both indexes, through the change set.
 */
public final class TestDeletedWithCodeDetector implements SignalDetector {
    private static final Set<ReferenceKind> USES = Set.of(
            ReferenceKind.CALL,
            ReferenceKind.SUPER_CALL,
            ReferenceKind.CONSTRUCTOR_CALL,
            ReferenceKind.METHOD_REF,
            ReferenceKind.FIELD_ACCESS);

    /** The most covered symbols a message names. */
    private static final int MAX_NAMED = 3;

    @Override
    public String kind() {
        return SignalKinds.TEST_DELETED_WITH_CODE;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.BOTH;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        if (!context.changes().symbolsComplete()) {
            notes.add("the index skipped some changed files, whose symbols are not looked at");
        }
        Map<SymbolId, ChangedSymbol> production = new HashMap<>();
        for (ChangedSymbol symbol : context.changes().symbols()) {
            if (!symbol.layer().testOnly() && symbol.baseId().isPresent()) {
                production.put(symbol.baseId().get(), symbol);
            }
        }
        Map<RepoPath, List<ReferenceFact>> references = new HashMap<>();
        for (ChangedSymbol symbol : context.changes().symbols()) {
            if (notes.full()) {
                break;
            }
            if (!symbol.kinds().contains(ChangeKind.REMOVED)) {
                continue;
            }
            Optional<SymbolFact> test = context.base()
                    .facts()
                    .symbol(context.base().commit(), symbol.baseId().orElseThrow());
            if (test.isEmpty() || !TestAnnotations.isTestMethod(test.get())) {
                continue;
            }
            RepoPath path = test.get().location().path();
            List<ReferenceFact> inFile = references.computeIfAbsent(
                    path,
                    p -> context.base().facts().referencesIn(context.base().commit(), p));
            Map<SymbolId, String> covered = new TreeMap<>();
            for (ReferenceFact r : inFile) {
                ChangedSymbol target = production.get(r.target());
                if (target != null
                        && USES.contains(r.kind())
                        && test.get().location().lines().contains(r.line())) {
                    covered.put(r.target(), target.kinds().contains(ChangeKind.REMOVED) ? "removed" : "changed");
                }
            }
            if (covered.isEmpty()) {
                continue;
            }
            List<String> named = covered.entrySet().stream()
                    .limit(MAX_NAMED)
                    .map(e -> Quote.of(e.getKey().simpleName()) + " (" + e.getValue() + ")")
                    .toList();
            String more = covered.size() > MAX_NAMED ? " and " + (covered.size() - MAX_NAMED) + " more" : "";
            notes.add(context.signal(
                    kind(),
                    Optional.of(test.get().id()),
                    Optional.of(path),
                    OptionalInt.empty(),
                    "test " + Quote.of(test.get().id().simpleName()) + " removed, and code it called is changed in"
                            + " this PR: " + String.join(", ", named) + more
                            + ": check that the change is still tested"));
        }
        return notes.detection();
    }
}
