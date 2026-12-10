package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A named symbol the PR changed: a type, method, constructor or field. Lambdas and anonymous classes are never
 * listed: a change inside one belongs to the nearest named member around it.
 *
 * @param baseId the id at the merge-base, absent for an added symbol
 * @param headId the id at the head, absent for a removed symbol. It differs from {@code baseId} after a change of
 *     parameter types, a rename or a move to another type
 * @param kind what the symbol declares, at the head when it exists there
 * @param kinds how it changed, never empty. {@link ChangeKind#ADDED} and {@link ChangeKind#REMOVED} stand alone
 * @param baseLocation the declaration at the merge-base, absent for an added symbol
 * @param headLocation the declaration at the head, absent for a removed symbol
 * @param hunks the hunks with a removed line in the base declaration or an added line in the head declaration, in
 *     diff order
 * @param layer the layer of its file at the head, or at the merge-base for a removed symbol
 */
public record ChangedSymbol(
        Optional<SymbolId> baseId,
        Optional<SymbolId> headId,
        SymbolKind kind,
        Set<ChangeKind> kinds,
        Optional<SourceLocation> baseLocation,
        Optional<SourceLocation> headLocation,
        List<FileHunk> hunks,
        Layer layer) {
    public ChangedSymbol {
        if (baseId.isEmpty() && headId.isEmpty()) {
            throw new IllegalArgumentException("a changed symbol has an id at one side at least");
        }
        if (baseId.isPresent() != baseLocation.isPresent() || headId.isPresent() != headLocation.isPresent()) {
            throw new IllegalArgumentException("a side has an id exactly when it has a location: " + baseId + headId);
        }
        if (kinds.isEmpty()) {
            throw new IllegalArgumentException("no change kind for " + headId.or(() -> baseId));
        }
        kinds = Collections.unmodifiableSet(EnumSet.copyOf(kinds));
        boolean added = baseId.isEmpty();
        boolean removed = headId.isEmpty();
        if (kinds.contains(ChangeKind.ADDED) != added
                || kinds.contains(ChangeKind.REMOVED) != removed
                || ((added || removed) && kinds.size() > 1)) {
            throw new IllegalArgumentException("ADDED is a head id alone, REMOVED a base id alone: " + kinds);
        }
        hunks = List.copyOf(hunks);
    }

    /** The head id, or the base id for a removed symbol. */
    public SymbolId id() {
        return headId.or(() -> baseId).orElseThrow();
    }

    /** The head declaration, or the base one for a removed symbol. */
    public SourceLocation location() {
        return headLocation.or(() -> baseLocation).orElseThrow();
    }

    /** The file at the merge-base, absent for an added symbol. */
    public Optional<RepoPath> basePath() {
        return baseLocation.map(SourceLocation::path);
    }

    /** The file at the head, absent for a removed symbol. */
    public Optional<RepoPath> headPath() {
        return headLocation.map(SourceLocation::path);
    }
}
