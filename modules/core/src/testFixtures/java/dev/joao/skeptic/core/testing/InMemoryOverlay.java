package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** An {@link OverlayQuery} over notes put into it. Staleness is taken from the notes, not computed. */
public final class InMemoryOverlay implements OverlayQuery {
    private final Optional<CommitSha> commit;
    private final Map<String, String> modulesByPrefix = new LinkedHashMap<>();
    private final List<OverlayNote> notes = new ArrayList<>();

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
                .toList();
    }

    @Override
    public List<OverlayNote> forModule(String module, CommitSha viewed) {
        return notes.stream().filter(n -> n.module().equals(module)).toList();
    }
}
