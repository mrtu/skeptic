package dev.joao.skeptic.graph.internal.paths;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.internal.query.CallerSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One shortest path per entry point, read off a {@link CallerSearch} (DESIGN §9.4). The search keeps each
 * caller's site at its smallest depth, so following callees down from an entry point gives a shortest path.
 *
 * <p>Steps run from the entry point downwards. Containment steps (a method holding a lambda or an anonymous
 * class) are left out, because the lambda's own id names its method and containment is not a call. A symbol
 * that is itself an entry point gets a path with no steps.
 */
public final class EntryPaths {
    private static final Comparator<EntryPath> ORDER = Comparator.<EntryPath>comparingInt(
                    p -> p.steps().size())
            .thenComparing(p -> p.entryPoint().symbol())
            .thenComparing(p -> p.entryPoint().displayName());

    /** The detail of a {@code TEST} entry point added for its test annotation, not recorded by the index. */
    public static final Map<String, String> BY_ANNOTATION = Map.of("from", "annotation");

    private EntryPaths() {}

    /** The paths, sorted shortest first and cut at {@code maxPaths}, truncated when cut or when the search was. */
    public static PathResult from(CallerSearch.Result search, List<EntryPointFact> entryPoints, int maxPaths) {
        Map<SymbolId, CallSite> siteOf = new HashMap<>();
        for (CallSite site : search.sites()) {
            siteOf.put(site.caller(), site);
        }
        List<EntryPath> paths = new ArrayList<>();
        for (EntryPointFact entryPoint : entryPoints) {
            SymbolId symbol = entryPoint.symbol();
            if (symbol.equals(search.target())) {
                paths.add(new EntryPath(entryPoint, List.of()));
            } else if (siteOf.containsKey(symbol)) {
                paths.add(new EntryPath(entryPoint, stepsDown(symbol, search.target(), siteOf)));
            }
        }
        // A cut list keeps the recorded entry points ahead of tests found by annotation, which can be many more, so a
        // symbol reached by a thousand tests keeps its main path (wave M3b review, N20-3). The kept paths are still
        // listed shortest first
        List<EntryPath> kept = paths.stream()
                .sorted(Comparator.comparing(EntryPaths::foundByAnnotation).thenComparing(ORDER))
                .limit(maxPaths)
                .sorted(ORDER)
                .toList();
        return new PathResult(kept, search.truncated() || paths.size() > maxPaths);
    }

    /** A test entry point added for its test annotation, not one the index recorded. */
    private static boolean foundByAnnotation(EntryPath path) {
        return BY_ANNOTATION.equals(path.entryPoint().detail());
    }

    private static List<CallSite> stepsDown(SymbolId from, SymbolId target, Map<SymbolId, CallSite> siteOf) {
        List<CallSite> steps = new ArrayList<>();
        Set<SymbolId> seen = new HashSet<>();
        SymbolId current = from;
        while (!current.equals(target) && seen.add(current)) {
            CallSite site = siteOf.get(current);
            if (site == null) {
                break;
            }
            if (!isContainment(site.kind())) {
                steps.add(site);
            }
            current = site.callee();
        }
        return steps;
    }

    private static boolean isContainment(ReferenceKind kind) {
        return kind == ReferenceKind.CONTAINS_LAMBDA || kind == ReferenceKind.CONTAINS_CLASS;
    }
}
