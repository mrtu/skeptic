package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * An {@link OverlayQuery} over notes put into it. A note is stale when it was put in stale, or when its path was
 * marked {@link #changed} at the viewed commit. A note put in as joined by name ({@link OverlayNote#byName}) keeps
 * the marker, as the reader fills it for a by-name join, and every symbol note viewed at a commit marked
 * {@link #unindexed} gets it.
 */
public final class InMemoryOverlay implements OverlayQuery {
    private final Optional<CommitSha> commit;
    private final Map<String, String> modulesByPrefix = new LinkedHashMap<>();
    private final List<OverlayNote> notes = new ArrayList<>();
    private final Set<Map.Entry<CommitSha, RepoPath>> changed = new HashSet<>();
    private final Set<CommitSha> unindexed = new HashSet<>();

    public InMemoryOverlay(Optional<CommitSha> commit) {
        this.commit = commit;
    }

    /** Files under {@code pathPrefix} belong to {@code module}. The longest prefix wins. */
    public InMemoryOverlay module(String module, String pathPrefix) {
        modulesByPrefix.put(pathPrefix, module);
        return this;
    }

    public InMemoryOverlay note(OverlayNote note) {
        notes.add(note);
        return this;
    }

    /** The file differs at {@code viewed} from the overlay commit, so notes on it are stale when viewed there. */
    public InMemoryOverlay changed(CommitSha viewed, String path) {
        changed.add(Map.entry(viewed, RepoPath.of(path)));
        return this;
    }

    /**
     * The index does not hold {@code viewed}, so every symbol note viewed there is joined by name only, a guess, as the
     * reader marks it. Module notes are never a guess.
     */
    public InMemoryOverlay unindexed(CommitSha viewed) {
        unindexed.add(viewed);
        return this;
    }

    @Override
    public Optional<CommitSha> overlayCommit() {
        return commit;
    }

    @Override
    public Optional<String> moduleOf(RepoPath path) {
        return modulesByPrefix.entrySet().stream()
                .filter(e -> path.value().startsWith(e.getKey()))
                .max(Map.Entry.comparingByKey((a, b) -> Integer.compare(a.length(), b.length())))
                .map(Map.Entry::getValue);
    }

    @Override
    public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
        return notes.stream()
                .filter(n -> n.symbol().equals(Optional.of(symbol)))
                .map(n -> at(n, viewed))
                .map(n -> unindexed.contains(viewed) && !n.byName()
                        ? new OverlayNote(n.module(), n.kind(), n.symbol(), n.path(), n.text(), n.stale(), true)
                        : n)
                .toList();
    }

    /** The module's notes but contract and logic, which stay per symbol as the reader keeps them. */
    @Override
    public List<OverlayNote> forModule(String module, CommitSha viewed) {
        return notes.stream()
                .filter(n -> n.module().equals(module))
                .filter(n -> !n.kind().equals("contract") && !n.kind().equals("logic"))
                .map(n -> at(n, viewed))
                .toList();
    }

    private OverlayNote at(OverlayNote n, CommitSha viewed) {
        boolean stale = n.stale()
                || n.path().map(p -> changed.contains(Map.entry(viewed, p))).orElse(false);
        return stale == n.stale()
                ? n
                : new OverlayNote(n.module(), n.kind(), n.symbol(), n.path(), n.text(), true, n.byName());
    }
}
