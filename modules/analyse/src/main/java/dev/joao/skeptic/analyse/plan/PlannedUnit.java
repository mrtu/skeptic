package dev.joao.skeptic.analyse.plan;

import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.Layer;
import dev.joao.skeptic.analyse.impact.SymbolImpact;
import dev.joao.skeptic.core.plan.ReviewUnit;
import java.util.List;

/**
 * A review unit with what it was built from.
 *
 * @param unit the unit as the plan carries it
 * @param kind how its members were grouped
 * @param layer its layer, the layer of its first member
 * @param symbols its changed symbols' impacts, the unit's main symbol first. Empty for a {@link Kind#FILES} unit
 * @param files the changed files a {@link Kind#FILES} unit holds, by path. Empty for the other kinds
 * @param risk its risk term by term
 */
public record PlannedUnit(
        ReviewUnit unit,
        Kind kind,
        Layer layer,
        List<SymbolImpact> symbols,
        List<ChangedFile> files,
        RiskBreakdown risk) {
    public PlannedUnit {
        symbols = List.copyOf(symbols);
        files = List.copyOf(files);
    }

    /** How a unit's members were grouped. */
    public enum Kind {
        /**
         * One changed member, with the changed members of its type that only it calls, or that only call it (a helper
         * or a delegating overload).
         */
        MEMBER,
        /** A type added whole, with its members. */
        ADDED_TYPE,
        /** A type removed whole, with its members. */
        REMOVED_TYPE,
        /**
         * A layer's changed files that hold no changed symbol: non-Java files, and Java files whose symbols are
         * unknown or unchanged (formatting, imports of a file with no type).
         */
        FILES
    }
}
