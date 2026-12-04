package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A declaration at one commit.
 *
 * @param name the simple name, e.g. {@code getExperimentById}, or {@code <init>} for constructors
 * @param signature a readable signature, e.g. {@code public Experiment getExperimentById(DataFetchingEnvironment env)}
 * @param location the whole declaration, including Javadoc and annotations
 * @param namePosition position range of the symbol's name within the declaration, for go-to-definition from use sites
 * @param enclosing the enclosing symbol, absent for top-level types
 * @param modifiers Java modifiers in lower case, e.g. {@code public}, {@code static}
 * @param annotations annotation type names as written or resolved, e.g. {@code org.junit.jupiter.api.Test}
 */
public record SymbolFact(
        SymbolId id,
        SymbolKind kind,
        String name,
        String signature,
        Optional<String> javadoc,
        SourceLocation location,
        NamePosition namePosition,
        Optional<SymbolId> enclosing,
        Set<String> modifiers,
        List<String> annotations) {
    public SymbolFact {
        modifiers = Set.copyOf(modifiers);
        annotations = List.copyOf(annotations);
    }
}
