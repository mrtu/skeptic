package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The head side of the changed files, for detectors that walk changed members in path order: each file's changed
 * lines, lexed text and index references, the last file's kept so a file is read once.
 */
final class HeadFiles {
    /** The reference kinds that run the target. */
    static final Set<ReferenceKind> CALLS =
            Set.of(ReferenceKind.CALL, ReferenceKind.SUPER_CALL, ReferenceKind.METHOD_REF);

    private final SignalContext context;
    private final Sources sources;
    private final Map<RepoPath, HeadLines> lines = new HashMap<>();
    private Optional<RepoPath> textPath = Optional.empty();
    private Optional<JavaText> text = Optional.empty();
    private Optional<RepoPath> referencesPath = Optional.empty();
    private List<ReferenceFact> references = List.of();

    HeadFiles(SignalContext context, Sources sources) {
        this.context = context;
        this.sources = sources;
        for (FileDiff file : context.diff().files()) {
            file.headPath().ifPresent(p -> lines.put(p, HeadLines.of(file)));
        }
    }

    /** The changed lines of a file at the head, empty for a file the diff does not change. */
    Optional<HeadLines> lines(RepoPath path) {
        return Optional.ofNullable(lines.get(path));
    }

    /** The file's head text lexed, empty when it is not read (a note says why). */
    Optional<JavaText> text(RepoPath path) {
        if (!textPath.equals(Optional.of(path))) {
            textPath = Optional.of(path);
            text = sources.read(context.head().commit(), path).map(JavaText::of);
        }
        return text;
    }

    /** The calls, method references and super calls made inside a member's declaration at the head. */
    List<ReferenceFact> callsIn(SymbolFact member) {
        RepoPath path = member.location().path();
        if (!referencesPath.equals(Optional.of(path))) {
            referencesPath = Optional.of(path);
            references = context.head().facts().referencesIn(context.head().commit(), path);
        }
        return references.stream()
                .filter(r ->
                        CALLS.contains(r.kind()) && member.location().lines().contains(r.line()))
                .toList();
    }
}
