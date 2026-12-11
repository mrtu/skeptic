package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.List;

/**
 * The entry point visitors of DESIGN §9.5 other than {@code MAIN}, one per kind, for {@code UnitVisitors.defaults()}.
 * Each is guarded: an exception in one costs that kind's remaining entry points of the unit and becomes a note,
 * never the unit's other facts.
 */
public final class EntryPointVisitors {

    private EntryPointVisitors() {}

    /** The visitors, writing their notes to {@code notes}. */
    public static List<UnitVisitor> all(EntryNotes notes) {
        return List.of(
                new Guarded("GraphQL", new GraphQlEntryPoints(notes), notes),
                new Guarded("REST", new RestEntryPoints(), notes),
                new Guarded("filter", new FilterEntryPoints(), notes),
                new Guarded("error handler", new ErrorHandlerEntryPoints(), notes),
                new Guarded("migration", new MigrationEntryPoints(), notes),
                new Guarded("background", new BackgroundEntryPoints(), notes),
                new Guarded("lifecycle", new LifecycleEntryPoints(), notes),
                new Guarded("test", new TestEntryPoints(), notes));
    }

    /** Runs a visitor, turning its exceptions into notes. */
    record Guarded(String kind, UnitVisitor visitor, EntryNotes notes) implements UnitVisitor, EntryNotes.Noting {
        @Override
        public void visit(UnitContext context) {
            try {
                visitor.visit(context);
            } catch (RuntimeException e) {
                notes.add(context.path().value() + ": " + kind + " entry points skipped: "
                        + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage())
                        + ".");
            }
        }
    }
}
