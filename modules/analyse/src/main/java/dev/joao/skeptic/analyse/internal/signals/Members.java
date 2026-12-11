package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The changed members of a PR at the head, and the named symbol around a head line. */
final class Members {
    private static final Comparator<SymbolFact> ORDER = Comparator.comparing(
                    (SymbolFact s) -> s.location().path())
            .thenComparingInt(s -> s.location().lines().start())
            .thenComparing(SymbolFact::id);

    private final SignalContext context;
    private final Map<RepoPath, List<SymbolFact>> headSymbols = new HashMap<>();

    Members(SignalContext context) {
        this.context = context;
    }

    /**
     * The methods and constructors the PR changed and that exist at the head, as the head's index declares them, in
     * path and line order. They come from the change set when both sides are indexed, and otherwise from the head
     * lines the diff touches. Needs the head's index. Notes when some files' symbols are unknown.
     */
    List<SymbolFact> changedCallables(Notes notes) {
        List<SymbolFact> out = new ArrayList<>();
        if (context.changes().symbolsAvailable()) {
            if (!context.changes().symbolsComplete()) {
                notes.add("the index skipped some changed files, whose symbols are not looked at");
            }
            for (ChangedSymbol symbol : context.changes().symbols()) {
                if (symbol.headId().isEmpty() || !isCallable(symbol.kind())) {
                    continue;
                }
                context.head()
                        .facts()
                        .symbol(context.head().commit(), symbol.headId().get())
                        .ifPresent(out::add);
            }
        } else {
            notes.add("the merge-base is not indexed: changed members found from the head lines the diff touches");
            for (FileDiff file : context.diff().files()) {
                if (file.headPath().isEmpty() || !file.headPath().get().isJava()) {
                    continue;
                }
                HeadLines lines = HeadLines.of(file);
                for (SymbolFact s : symbolsIn(file.headPath().get())) {
                    if (isCallable(s.kind())
                            && lines.touches(
                                    s.location().lines().start(),
                                    s.location().lines().end())) {
                        out.add(s);
                    }
                }
            }
        }
        out.sort(ORDER);
        return out;
    }

    /** True for the changed symbol kinds that name a body worth a call-graph question. */
    static boolean isCallable(SymbolKind kind) {
        return kind == SymbolKind.METHOD || kind == SymbolKind.CONSTRUCTOR;
    }

    /** True for a changed symbol that holds new or changed code at the head. */
    static boolean changesCode(ChangedSymbol symbol) {
        return symbol.headId().isPresent()
                && (symbol.kinds().contains(ChangeKind.ADDED)
                        || symbol.kinds().contains(ChangeKind.BODY)
                        || symbol.kinds().contains(ChangeKind.SIGNATURE));
    }

    /**
     * The innermost named symbol around a head line: a changed symbol of the change set, or when it has none there
     * and the head is indexed, the innermost declaration of the head's index that is not a lambda or an anonymous
     * class.
     */
    Optional<SymbolId> around(RepoPath path, int line) {
        Optional<SymbolId> changed = context.changes().symbols().stream()
                .filter(s -> s.headLocation().map(l -> contains(l, path, line)).orElse(false))
                .min(Comparator.comparingInt((ChangedSymbol s) ->
                                s.headLocation().orElseThrow().lines().length())
                        .thenComparing(ChangedSymbol::id))
                .map(ChangedSymbol::id);
        if (changed.isPresent() || !context.head().ready()) {
            return changed;
        }
        return symbolsIn(path).stream()
                .filter(s -> s.kind() != SymbolKind.LAMBDA && s.kind() != SymbolKind.ANONYMOUS_CLASS)
                .filter(s -> contains(s.location(), path, line))
                .min(Comparator.comparingInt(
                                (SymbolFact s) -> s.location().lines().length())
                        .thenComparing(SymbolFact::id))
                .map(SymbolFact::id);
    }

    private static boolean contains(SourceLocation location, RepoPath path, int line) {
        return location.path().equals(path) && location.lines().contains(line);
    }

    /** The head's declarations in a file, read once per file. Empty when the head is not indexed. */
    List<SymbolFact> symbolsIn(RepoPath path) {
        if (!context.head().ready()) {
            return List.of();
        }
        return headSymbols.computeIfAbsent(
                path, p -> context.head().facts().symbolsIn(context.head().commit(), p));
    }
}
