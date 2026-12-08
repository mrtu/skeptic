package dev.joao.skeptic.index.internal.extract;

import java.util.List;

/** The visitors every index run uses. IDX-2 adds its entry point visitors here. */
public final class UnitVisitors {

    private UnitVisitors() {}

    public static List<UnitVisitor> defaults() {
        return List.of(new MainEntryPoints());
    }
}
