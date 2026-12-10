package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import java.util.List;
import java.util.Optional;

/**
 * One overlay module as loaded: its declaration in {@code global-index.yaml} and its five files, cleaned and bounded.
 * A file that could not be read contributes nothing.
 */
public record ModuleData(
        Decl decl,
        Meta meta,
        List<Entry> entries,
        List<FindingData> findings,
        List<SurfaceData> surfaces,
        List<String> dependencies) {
    public ModuleData {
        entries = List.copyOf(entries);
        findings = List.copyOf(findings);
        surfaces = List.copyOf(surfaces);
        dependencies = List.copyOf(dependencies);
    }

    /** Whether the path lies under one of the module's scope paths. */
    public boolean owns(RepoPath path) {
        return decl.scopes().stream().anyMatch(path.value()::startsWith);
    }

    /**
     * A module in {@code global-index.yaml}.
     *
     * @param scopes repository path prefixes, each ending in {@code /}
     * @param dir the module's directory in the checkout, holding {@code .ai/}
     */
    public record Decl(String name, List<String> scopes, String dir) {
        public Decl {
            scopes = List.copyOf(scopes);
        }
    }

    /** From {@code meta.json}. */
    public record Meta(Optional<String> sourceHash, Optional<String> reviewedAt) {
        static final Meta NONE = new Meta(Optional.empty(), Optional.empty());
    }

    /** A symbol entry from {@code index.json}. */
    public record Entry(
            String raw,
            OverlaySymbolName name,
            Optional<RepoPath> file,
            Optional<String> contract,
            Optional<String> logic,
            List<FlagData> flags) {
        public Entry {
            flags = List.copyOf(flags);
        }
    }

    /** A flag on an entry. */
    public record FlagData(String note, String evidence, Optional<OverlayEvidence> location) {}

    /** A finding from {@code findings.json}. */
    public record FindingData(
            String id,
            String status,
            String summary,
            Optional<String> kind,
            Optional<String> severity,
            Optional<String> symbol,
            List<OverlayEvidence> evidence) {
        public FindingData {
            evidence = List.copyOf(evidence);
        }
    }

    /**
     * A surface from {@code surfaces.json}, of any kind.
     *
     * @param label a short display text, e.g. {@code GET /api/x} or {@code Query.experiment}
     * @param typed the surface for {@code OverlaySurfaces}, for routes and GraphQL fields
     */
    public record SurfaceData(String kind, String label, RepoPath file, int line, Optional<OverlaySurface> typed) {}
}
