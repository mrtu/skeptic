package dev.joao.skeptic.core.git;

import java.util.List;

/**
 * A unified diff hunk. Starts are 1-based. A count of zero means the side is empty, in which case the
 * start is the line after which the change applies, as in {@code @@ -0,0 +1,3 @@}.
 */
public record Hunk(int baseStart, int baseCount, int headStart, int headCount, List<DiffLine> lines) {
    public Hunk {
        lines = List.copyOf(lines);
    }

    /** {@code @@ -a,b +c,d @@} */
    public String header() {
        return "@@ -" + baseStart + "," + baseCount + " +" + headStart + "," + headCount + " @@";
    }
}
