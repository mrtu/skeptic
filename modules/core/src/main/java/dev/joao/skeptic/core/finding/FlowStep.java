package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * One node of a finding's flow, e.g. from an entry point to the faulty line.
 *
 * @param computed true when Skeptic filled it in from the call graph rather than the agent stating it
 */
public record FlowStep(
        Optional<SymbolId> symbol, Optional<RepoPath> path, OptionalInt line, String note, boolean computed) {}
