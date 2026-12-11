package dev.joao.skeptic.analyse.impact;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CrossCutting;
import java.util.List;

/**
 * A cross-cutting symbol a changed symbol is, or runs under (DESIGN §6.4, GRF-2): a change there applies to every entry
 * point the marker counts, which is reported, never traced.
 *
 * @param marker the wrapper, filter or error handler, with how many entry points it applies to
 * @param self true when the changed symbol is the cross-cutting one itself
 * @param steps for a symbol under the marker, the calls from the marker's symbol down to it, from the top. Empty for
 *     {@code self}, and when the callers search did not hold the whole chain
 */
public record CrossCuttingReach(CrossCutting marker, boolean self, List<CallSite> steps) {
    public CrossCuttingReach {
        steps = List.copyOf(steps);
        if (self && !steps.isEmpty()) {
            throw new IllegalArgumentException("a cross-cutting symbol has no steps down to itself");
        }
    }

    /**
     * The marker in words, for people and the agent: "affects every GraphQL field it wraps (571)" for a wrapper,
     * "affects every matching request (N entry points)" for a filter, "affects the errors of every matching request (N
     * entry points)" for an error handler, prefixed "runs under a cross-cutting symbol: " for a symbol under one.
     * Symbol names are left out: the caller quotes them.
     */
    public String summary() {
        String what = switch (marker.kind()) {
            case GRAPHQL_WRAPPER -> "every GraphQL field it wraps (" + marker.wraps() + ")";
            case SERVLET_FILTER -> "every matching request (" + marker.wraps() + " entry points)";
            case ERROR_HANDLER -> "the errors of every matching request (" + marker.wraps() + " entry points)";
            case OTHER -> "every entry point it applies to (" + marker.wraps() + ")";
        };
        return (self ? "affects " : "runs under a cross-cutting symbol: affects ") + what;
    }
}
