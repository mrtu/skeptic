package dev.joao.skeptic.index.internal.extract;

import dev.joao.skeptic.index.internal.entry.EntryNotes;
import dev.joao.skeptic.index.internal.entry.EntryPointVisitors;
import java.util.ArrayList;
import java.util.List;

/**
 * The visitors every index run uses: {@link MainEntryPoints} and one per entry point kind of DESIGN §9.5. Each call
 * returns fresh visitors sharing one {@code EntryNotes}, which the indexer drains around each run.
 */
public final class UnitVisitors {

    private UnitVisitors() {}

    public static List<UnitVisitor> defaults() {
        List<UnitVisitor> visitors = new ArrayList<>();
        visitors.add(new MainEntryPoints());
        visitors.addAll(EntryPointVisitors.all(new EntryNotes()));
        return List.copyOf(visitors);
    }
}
