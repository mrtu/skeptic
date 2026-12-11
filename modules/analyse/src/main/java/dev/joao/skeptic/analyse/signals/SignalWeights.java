package dev.joao.skeptic.analyse.signals;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The weight of each signal kind, the {@code sum(signal weights)} term of the risk formula (DESIGN §6.6). A weight says
 * how much a signal raises a review unit's place in the plan, not how likely it is to be a bug.
 *
 * <p>The defaults ({@link #DEFAULTS}) put what can break callers or data first: a new entry point, a GraphQL field
 * removed and an applied migration edited (3.0), tenant scope (2.5), a field retyped (2.5), calls in loops and a test
 * deleted with its code (2.0), then error handling, timeouts, disabled and untested code (1.0 to 1.5), and last the
 * additions (config 0.5, dependency 1.0) and a {@code TODO} (0.25).
 */
public final class SignalWeights {
    /** The default weight of every kind in {@link SignalKinds#ALL}. */
    public static final Map<String, Double> DEFAULTS;

    static {
        Map<String, Double> d = new LinkedHashMap<>();
        d.put(SignalKinds.NEW_ENTRY_POINT, 3.0);
        d.put(SignalKinds.GRAPHQL_FIELD_REMOVED, 3.0);
        d.put(SignalKinds.GRAPHQL_FIELD_RETYPED, 2.5);
        d.put(SignalKinds.BROAD_CATCH, 1.0);
        d.put(SignalKinds.EMPTY_CATCH, 1.5);
        d.put(SignalKinds.QUERY_IN_LOOP, 2.0);
        d.put(SignalKinds.HTTP_IN_LOOP, 2.0);
        d.put(SignalKinds.OUTBOUND_CALL_WITHOUT_TIMEOUT, 1.5);
        d.put(SignalKinds.DAO_WITHOUT_TENANT_SCOPE, 2.5);
        d.put(SignalKinds.NEW_CONFIG_KEY, 0.5);
        d.put(SignalKinds.NEW_DEPENDENCY, 1.0);
        d.put(SignalKinds.UNTESTED_CHANGE, 1.5);
        d.put(SignalKinds.TEST_DELETED_WITH_CODE, 2.0);
        d.put(SignalKinds.TEST_DISABLED, 1.5);
        d.put(SignalKinds.APPLIED_MIGRATION_EDITED, 3.0);
        d.put(SignalKinds.HIGH_FAN_IN, 1.0);
        d.put(SignalKinds.TODO_WITHOUT_TICKET, 0.25);
        DEFAULTS = Map.copyOf(d);
    }

    private final Map<String, Double> weights;

    private SignalWeights(Map<String, Double> weights) {
        this.weights = Map.copyOf(weights);
    }

    /** The default weights. */
    public static SignalWeights defaults() {
        return new SignalWeights(DEFAULTS);
    }

    /**
     * The default weights with some replaced.
     *
     * @throws IllegalArgumentException for a kind not in {@link SignalKinds#ALL}, or a weight that is negative or not
     *     finite
     */
    public static SignalWeights withOverrides(Map<String, Double> overrides) {
        Map<String, Double> merged = new HashMap<>(DEFAULTS);
        for (Map.Entry<String, Double> e : new TreeMap<>(overrides).entrySet()) {
            if (!DEFAULTS.containsKey(e.getKey())) {
                throw new IllegalArgumentException("unknown signal kind: " + e.getKey());
            }
            double w = e.getValue();
            if (!Double.isFinite(w) || w < 0) {
                throw new IllegalArgumentException("signal weight must be finite and not negative: " + e);
            }
            merged.put(e.getKey(), w);
        }
        return new SignalWeights(merged);
    }

    /**
     * The weight of a kind.
     *
     * @throws IllegalArgumentException for a kind not in {@link SignalKinds#ALL}
     */
    public double weight(String kind) {
        Double w = weights.get(kind);
        if (w == null) {
            throw new IllegalArgumentException("unknown signal kind: " + kind);
        }
        return w;
    }

    /** Every kind's weight. */
    public Map<String, Double> asMap() {
        return weights;
    }
}
