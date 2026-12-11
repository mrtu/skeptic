package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.code.TestAnnotations;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@code untested-change}: a changed method or constructor with new or changed code that no {@code TEST} entry point
 * reaches in the head's call graph, searching callers up to {@link #DEPTH} deep. Test code itself, abstract and
 * interface methods without a body are left out, and a search cut at a limit is noted, not read as untested. At most
 * {@link #MAX_SYMBOLS} members are searched. Needs the head's index.
 */
public final class UntestedChangeDetector implements SignalDetector {
    /** How deep the search for tests goes, as the impact stage's (DESIGN §6.4). */
    static final int DEPTH = 8;

    /** The most changed members one run searches from. */
    static final int MAX_SYMBOLS = 300;

    @Override
    public String kind() {
        return SignalKinds.UNTESTED_CHANGE;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.HEAD;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Set<RepoPath> testFiles = context.changes().files().stream()
                .filter(f -> f.layer().testOnly())
                .map(ChangedFile::path)
                .collect(Collectors.toSet());
        Optional<Set<SymbolId>> withCode = context.changes().symbolsAvailable()
                ? Optional.of(context.changes().symbols().stream()
                        .filter(Members::changesCode)
                        .map(ChangedSymbol::id)
                        .collect(Collectors.toSet()))
                : Optional.empty();
        List<SymbolFact> candidates = new ArrayList<>();
        for (SymbolFact member : new Members(context).changedCallables(notes)) {
            if (!testFiles.contains(member.location().path())
                    && withCode.map(ids -> ids.contains(member.id())).orElse(true)
                    && !TestAnnotations.isTestMethod(member)
                    && hasBody(context, member)) {
                candidates.add(member);
            }
        }
        if (candidates.size() > MAX_SYMBOLS) {
            notes.add("tests searched for the first " + MAX_SYMBOLS + " of " + candidates.size() + " changed members");
        }
        int cut = 0;
        for (SymbolFact member : candidates.stream().limit(MAX_SYMBOLS).toList()) {
            PathResult paths = context.head().intel().searchPaths(context.head().commit(), member.id(), DEPTH);
            if (!paths.recordedKinds().contains(EntryPointKind.TEST) && !paths.testsFromAnnotations()) {
                notes.add("the head's index records no test entry points, so reachability from tests is unknown");
                break;
            }
            if (paths.paths().stream().anyMatch(p -> p.entryPoint().kind() == EntryPointKind.TEST)) {
                continue;
            }
            if (paths.truncated()) {
                cut++;
                continue;
            }
            notes.add(context.signal(
                    kind(),
                    Optional.of(member.id()),
                    Optional.of(member.location().path()),
                    OptionalInt.of(member.namePosition().line()),
                    "no test reaches " + Quote.of(member.id().simpleName()) + " in the head's call graph (callers up"
                            + " to " + DEPTH + " deep): check how this change is tested"));
        }
        if (cut > 0) {
            notes.add(cut + " members not judged: the search for tests stopped at a limit");
        }
        return notes.detection();
    }

    /** False for an abstract method, or an interface method that is neither default, static nor private. */
    private static boolean hasBody(SignalContext context, SymbolFact member) {
        if (member.modifiers().contains("abstract")) {
            return false;
        }
        if (member.kind() != SymbolKind.METHOD
                || member.modifiers().contains("default")
                || member.modifiers().contains("static")
                || member.modifiers().contains("private")
                || member.enclosing().isEmpty()) {
            return true;
        }
        return context.head()
                .facts()
                .symbol(context.head().commit(), member.enclosing().get())
                .map(type -> type.kind() != SymbolKind.INTERFACE && type.kind() != SymbolKind.ANNOTATION)
                .orElse(true);
    }
}
