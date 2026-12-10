package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.Snapshot.Located;
import dev.joao.skeptic.overlay.read.JoinKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Joins overlay entries to an index symbol by module, file and name (DESIGN §9.6).
 *
 * <p>With the viewed commit indexed, an entry matches when its type and member name match, its file is the symbol's
 * file (or, when it names no file, the file lies in its module's scope), and its parameters match when it gives any.
 * An entry without parameters goes to every overload, marked ambiguous. Without an index, or for a symbol the index
 * does not hold, only type, member name and any parameters are compared, and the match says so. When no entry's
 * file matches, the code may have moved: entries are matched by name then too, except those whose file still holds
 * code at the viewed commit.
 */
public final class SymbolJoin {
    private final CodeFacts facts;

    public SymbolJoin(CodeFacts facts) {
        this.facts = facts;
    }

    /**
     * An entry joined to a symbol.
     *
     * @param file the entry's file, or the symbol's file in the index when the entry names none
     */
    public record Match(ModuleData module, Entry entry, Optional<RepoPath> file, JoinKind join, boolean ambiguous) {}

    public List<Match> matches(Snapshot snapshot, SymbolId symbol, CommitSha viewed) {
        Optional<OverlaySymbolName> name = OverlaySymbolName.parse(symbol.value());
        if (name.isEmpty()) {
            return List.of();
        }
        List<Located> candidates = snapshot.entries(name.get().key());
        if (candidates.isEmpty()) {
            return List.of();
        }
        try {
            return facts.snapshot(f -> join(f, candidates, symbol, name.get(), viewed));
        } catch (IndexBusyException e) {
            return byName(candidates, name.get());
        }
    }

    private List<Match> join(
            CodeFacts f, List<Located> candidates, SymbolId symbol, OverlaySymbolName name, CommitSha viewed) {
        boolean indexed = f.status(viewed)
                .filter(s -> s.state() == IndexStatus.State.READY)
                .isPresent();
        Optional<SymbolFact> fact = indexed ? f.symbol(viewed, symbol) : Optional.empty();
        if (fact.isEmpty()) {
            return byName(candidates, name);
        }
        RepoPath path = fact.get().location().path();
        List<Match> out = new ArrayList<>();
        Optional<Boolean> overloaded = Optional.empty();
        for (Located c : candidates) {
            Entry e = c.entry();
            boolean fileMatches =
                    e.file().map(path::equals).orElseGet(() -> c.module().owns(path));
            if (!fileMatches || !e.name().sameParams(name)) {
                continue;
            }
            boolean ambiguous = false;
            if (!name.isType() && e.name().params().isEmpty()) {
                if (overloaded.isEmpty()) {
                    overloaded = Optional.of(overloads(f, viewed, path, name) > 1);
                }
                ambiguous = overloaded.get();
            }
            out.add(new Match(c.module(), e, e.file().or(() -> Optional.of(path)), JoinKind.INDEX, ambiguous));
        }
        if (!out.isEmpty()) {
            return out;
        }
        // A type and member of that name exist, but in another file than the entry says: the code may have moved
        // since the overlay was written. Show such an entry as a guess, but only when its file holds no code any
        // more. While it does, the entry is about that file's declaration, not this one
        List<Located> moved = candidates.stream()
                .filter(c -> c.entry()
                        .file()
                        .filter(file -> holdsCode(f, viewed, file))
                        .isEmpty())
                .toList();
        return byName(moved, name);
    }

    private static boolean holdsCode(CodeFacts f, CommitSha viewed, RepoPath file) {
        return !f.symbolsIn(viewed, file).isEmpty();
    }

    private static long overloads(CodeFacts f, CommitSha viewed, RepoPath path, OverlaySymbolName name) {
        return f.symbolsIn(viewed, path).stream()
                .filter(s -> !s.kind().isType())
                .map(s -> OverlaySymbolName.parse(s.id().value()))
                .filter(n -> n.isPresent() && n.get().key().equals(name.key()))
                .count();
    }

    private static List<Match> byName(List<Located> candidates, OverlaySymbolName name) {
        return candidates.stream()
                .filter(c -> c.entry().name().sameParams(name))
                .map(c -> new Match(c.module(), c.entry(), c.entry().file(), JoinKind.NAME, false))
                .toList();
    }
}
