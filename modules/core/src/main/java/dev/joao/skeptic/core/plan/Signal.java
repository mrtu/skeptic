package dev.joao.skeptic.core.plan;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * A reason to look (DESIGN §6.5), not a finding.
 *
 * @param kind kebab-case, e.g. {@code new-entry-point}, {@code broad-catch}, {@code query-in-loop}
 */
public record Signal(
        String kind,
        Optional<SymbolId> symbol,
        Optional<RepoPath> path,
        OptionalInt line,
        String message,
        double weight) {}
