package dev.joao.skeptic.index.internal.extract;

import java.util.Map;
import java.util.TreeMap;

/**
 * Call site resolution for one commit, with S1's strict metric: the share of calls into the repository's own code
 * that resolved, where every unresolved call counts as one into own code unless its receiver type is known and comes
 * from a library. "Own code" is any type bound from source, including generated sources, which generalises S1's
 * {@code io.netspring.} prefix without configuration.
 */
public final class ResolutionStats {

    /** The bucket for unresolved calls whose receiver type is itself unknown. */
    public static final String UNKNOWN_RECEIVER = "(unknown)";

    private int callSites;
    private int resolved;
    private int resolvedOwn;
    private int unresolved;
    private int unresolvedLibrary;
    private final Map<String, Integer> unresolvedByPackage = new TreeMap<>();

    void resolved(boolean own) {
        callSites++;
        resolved++;
        if (own) {
            resolvedOwn++;
        }
    }

    /**
     * An unresolved call site.
     *
     * @param receiverPackage the package of the receiver's type when that type is known
     * @param libraryReceiver true when the receiver's type is known and not from source
     */
    void unresolved(String receiverPackage, boolean libraryReceiver) {
        callSites++;
        unresolved++;
        if (libraryReceiver) {
            unresolvedLibrary++;
        }
        unresolvedByPackage.merge(receiverPackage, 1, Integer::sum);
    }

    public int callSites() {
        return callSites;
    }

    public int resolvedCallSites() {
        return resolved;
    }

    public int unresolvedCallSites() {
        return unresolved;
    }

    /** Strict resolution of calls into own code, 0 to 1. A commit with no such calls resolves fully. */
    public double strictRate() {
        int own = resolvedOwn + unresolved - unresolvedLibrary;
        return own == 0 ? 1.0 : (double) resolvedOwn / own;
    }

    /** Unresolved call sites per receiver package, {@link #UNKNOWN_RECEIVER} when the receiver type is unknown. */
    public Map<String, Integer> unresolvedByPackage() {
        return Map.copyOf(unresolvedByPackage);
    }
}
