package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.Snapshot.Located;
import dev.joao.skeptic.overlay.read.JoinKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Joins overlay entries to an index symbol (DESIGN §9.6, overlay format §1.4). Entry names carry simple type names
 * only, no package and no parameters, so an entry is a candidate when its types are the innermost of the symbol's type
 * and its member is the symbol's.
 *
 * <p>With the viewed commit indexed, a candidate matches when its file is the symbol's file. An entry about a method
 * goes to every overload, marked ambiguous when there is more than one. Without an index, or for a symbol the index does
 * not hold, every candidate matches by name, and the match says so. When no candidate's file matches, the code may have
 * moved: candidates are matched by name then too, except those whose file still holds code at the viewed commit.
 */
public final class SymbolJoin {
    private final CodeFacts facts;

    public SymbolJoin(CodeFacts facts) {
        this.facts = facts;
    }

    /**
     * An entry joined to a symbol.
     *
     * @param lines the symbol's lines at the viewed commit, for a join through the index
     */
    public record Match(ModuleData module, Entry entry, JoinKind join, boolean ambiguous, Optional<LineRange> lines) {}

    public List<Match> matches(Snapshot snapshot, SymbolId symbol, CommitSha viewed) {
        Optional<OverlaySymbolName> name = OverlaySymbolName.parse(symbol.value());
        if (name.isEmpty()) {
            return List.of();
        }
        List<Located> candidates = snapshot.entries(name.get().simpleKey()).stream()
                .filter(c -> c.entry().name().filter(n -> n.names(name.get())).isPresent())
                .toList();
        if (candidates.isEmpty()) {
            return List.of();
        }
        try {
            return facts.snapshot(f -> join(f, candidates, symbol, name.get(), viewed));
        } catch (IndexBusyException e) {
            return byName(candidates);
        }
    }

    private List<Match> join(
            CodeFacts f, List<Located> candidates, SymbolId symbol, OverlaySymbolName name, CommitSha viewed) {
        boolean indexed = f.status(viewed)
                .filter(s -> s.state() == IndexStatus.State.READY)
                .isPresent();
        Optional<SymbolFact> fact = indexed ? f.symbol(viewed, symbol) : Optional.empty();
        if (fact.isEmpty()) {
            return byName(candidates);
        }
        RepoPath path = fact.get().location().path();
        LineRange lines = fact.get().location().lines();
        boolean ambiguous = !name.isType() && overloads(f, viewed, path, name) > 1;
        List<Match> out = new ArrayList<>();
        for (Located c : candidates) {
            if (c.entry().file().filter(path::equals).isPresent()) {
                out.add(new Match(c.module(), c.entry(), JoinKind.INDEX, ambiguous, Optional.of(lines)));
            }
        }
        if (!out.isEmpty()) {
            return out;
        }
        // The name matches, but the entry names another file: the code may have moved since the overlay was written.
        // Show such an entry as a guess, but only when its file holds no code any more. While it does, the entry is
        // about that file's declaration, not this one
        return byName(candidates.stream()
                .filter(c -> c.entry()
                        .file()
                        .filter(file -> holdsCode(f, viewed, file))
                        .isEmpty())
                .toList());
    }

    private static boolean holdsCode(CodeFacts f, CommitSha viewed, RepoPath file) {
        return !f.symbolsIn(viewed, file).isEmpty();
    }

    /** The members of the symbol's type in its file with its name: more than one is an overloaded name. */
    private static long overloads(CodeFacts f, CommitSha viewed, RepoPath path, OverlaySymbolName name) {
        return f.symbolsIn(viewed, path).stream()
                .filter(s -> !s.kind().isType())
                .map(s -> OverlaySymbolName.parse(s.id().value()))
                .filter(n -> n.isPresent() && n.get().key().equals(name.key()))
                .count();
    }

    private static List<Match> byName(List<Located> candidates) {
        return candidates.stream()
                .map(c -> new Match(c.module(), c.entry(), JoinKind.NAME, false, Optional.empty()))
                .toList();
    }
}
