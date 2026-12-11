package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlayQuestion;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import java.util.List;
import java.util.Optional;

/**
 * One overlay module as loaded: where it is, and its files under {@code .ai/}, cleaned and bounded, with every path
 * resolved to a repository path. A file that could not be read contributes nothing.
 *
 * @param questions from {@code meta.json} {@code entryPoints}, then the module's {@code global-index.yaml}
 */
public record ModuleData(
        Decl decl,
        Meta meta,
        List<Entry> entries,
        List<FindingData> findings,
        List<SurfaceData> surfaces,
        List<String> dependencies,
        List<OverlayQuestion> questions) {
    public ModuleData {
        entries = List.copyOf(entries);
        findings = List.copyOf(findings);
        surfaces = List.copyOf(surfaces);
        dependencies = List.copyOf(dependencies);
        questions = List.copyOf(questions);
    }

    /** Whether the path lies under the module's scope path. The root module owns every path. */
    public boolean owns(RepoPath path) {
        return path.value().startsWith(decl.scope());
    }

    /**
     * A module: a directory holding {@code .ai/meta.json} (overlay format §1.2).
     *
     * @param name the directory relative to the checkout root, {@code .} for the root, as the overlay CLI names it
     * @param dir the directory, empty for the root
     * @param scope the repository path prefix the module owns, ending in {@code /}, or empty for the root module
     */
    public record Decl(String name, String dir, String scope) {
        /** A file in the module's {@code .ai/} directory, relative to the checkout root. */
        public String aiFile(String file) {
            return dir.isEmpty() ? ".ai/" + file : dir + "/.ai/" + file;
        }
    }

    /**
     * From {@code meta.json}.
     *
     * @param scopePath {@code scope.path} as written, absent when not given
     */
    public record Meta(
            Optional<String> sourceHash,
            Optional<String> reviewedAt,
            Optional<String> reviewedBy,
            Optional<String> scopePath,
            List<RawQuestion> questions) {
        static final Meta NONE =
                new Meta(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), List.of());

        public Meta {
            questions = List.copyOf(questions);
        }
    }

    /** A question with its files as written, before they are resolved against the module's scope. */
    public record RawQuestion(String question, List<String> files) {
        public RawQuestion {
            files = List.copyOf(files);
        }
    }

    /**
     * An entry from {@code index.json}.
     *
     * @param raw the {@code name} as written, with any namespace prefix
     * @param name the name split for the join, absent for an entry the join can't use (not a Java type or member)
     * @param file the entry's file as a repository path
     */
    public record Entry(
            String raw,
            String kind,
            Optional<EntryName> name,
            Optional<RepoPath> file,
            Optional<String> contract,
            Optional<String> logic,
            List<FlagData> flags) {
        public Entry {
            flags = List.copyOf(flags);
        }
    }

    /**
     * A flag on an entry.
     *
     * @param evidence the {@code file:line} the note cites, as a repository path, or empty
     */
    public record FlagData(String note, String evidence, Optional<OverlayEvidence> location, Optional<String> at) {}

    /** A finding from {@code findings.json}, its evidence resolved to repository paths. */
    public record FindingData(
            String id,
            String status,
            String summary,
            Optional<String> kind,
            Optional<String> severity,
            Optional<String> sourceHash,
            List<OverlayEvidence> evidence) {
        public FindingData {
            evidence = List.copyOf(evidence);
        }
    }

    /**
     * A surface from {@code surfaces.json} {@code entries}, of any kind.
     *
     * @param label a short display text, e.g. {@code GET /api/x} or {@code Query.experiment}
     * @param typed the surface for {@code OverlaySurfaces}, for routes and GraphQL fields
     */
    public record SurfaceData(String kind, String label, RepoPath file, int line, Optional<OverlaySurface> typed) {}
}
