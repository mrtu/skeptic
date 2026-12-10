package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.analyse.internal.changes.ChangeComputation;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;

/**
 * The changes stage (DESIGN §6.3): maps a PR's hunks to the named symbols that enclose them at the merge-base and the
 * head, classifies each change, and gives every changed file its layer. Deterministic and side-effect free. The
 * pairing rules are in the module README.
 */
public final class ChangeAnalyser {
    private final LayerRules rules;

    /** An analyser with the default layer rules. */
    public ChangeAnalyser() {
        this(LayerRules.defaults());
    }

    public ChangeAnalyser(LayerRules rules) {
        this.rules = rules;
    }

    /**
     * The change set of a PR. The sides are the diff's merge-base and head. When either is not indexed, the change
     * set says so and lists the files with their layers but no symbols.
     *
     * @param scope the review being analysed. Its head must be the diff's head
     * @param diff the PR's three-dot diff
     * @param facts the index, read as one snapshot
     * @param git the commits' objects, for declaration source and the merge-base's {@code CLAUDE.md} files
     * @throws IllegalArgumentException when the scope's head is not the diff's head
     */
    public ChangeSet analyse(ReviewScope scope, PrDiff diff, CodeFacts facts, GitObjects git) {
        if (!scope.head().equals(diff.head())) {
            throw new IllegalArgumentException(
                    "the diff's head " + diff.head() + " is not the scope's head " + scope.head());
        }
        return facts.snapshot(snapshot -> ChangeComputation.compute(diff, snapshot, git, rules));
    }
}
