package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.SymbolFact;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code new-entry-point}: an entry point at the head (DESIGN §9.5) the merge-base does not have, so a new way in to
 * check for authorisation. Tests are not entry points here. An entry point is matched across the sides by what it
 * serves, so moving its resolver is not new:
 *
 * <ul>
 *   <li>GraphQL: its {@code type} and {@code field} detail keys
 *   <li>REST: its {@code verb} and {@code path} detail keys
 *   <li>background tasks: their display name, counted, since a lambda's id shifts when code above it changes
 *   <li>the rest: the symbol
 * </ul>
 *
 * When the merge-base records no entry point of a kind and the head records more than {@link #MAX_FIRST_OF_KIND}, the
 * kind is taken as one the merge-base's index did not extract, and noted rather than signalled. Needs both indexes.
 */
public final class NewEntryPointDetector implements SignalDetector {
    /** More new entry points of a kind the merge-base has none of than this reads as an index difference. */
    static final int MAX_FIRST_OF_KIND = 20;

    @Override
    public String kind() {
        return SignalKinds.NEW_ENTRY_POINT;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.BOTH;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        List<EntryPointFact> base =
                context.base().facts().entryPoints(context.base().commit());
        List<EntryPointFact> head =
                context.head().facts().entryPoints(context.head().commit());
        Map<String, Integer> before = new HashMap<>();
        Map<EntryPointKind, Integer> baseKinds = new EnumMap<>(EntryPointKind.class);
        for (EntryPointFact e : base) {
            before.merge(key(e), 1, Integer::sum);
            baseKinds.merge(e.kind(), 1, Integer::sum);
        }
        Map<EntryPointKind, List<EntryPointFact>> fresh = new EnumMap<>(EntryPointKind.class);
        for (EntryPointFact e : head.stream()
                .sorted(Comparator.comparing((EntryPointFact e) -> e.symbol())
                        .thenComparing(EntryPointFact::displayName))
                .toList()) {
            if (e.kind() == EntryPointKind.TEST) {
                continue;
            }
            String key = key(e);
            int left = before.getOrDefault(key, 0);
            if (left > 0) {
                before.put(key, left - 1);
            } else {
                fresh.computeIfAbsent(e.kind(), k -> new ArrayList<>()).add(e);
            }
        }
        for (Map.Entry<EntryPointKind, List<EntryPointFact>> group : fresh.entrySet()) {
            if (!baseKinds.containsKey(group.getKey()) && group.getValue().size() > MAX_FIRST_OF_KIND) {
                notes.add(group.getValue().size() + " " + group.getKey() + " entry points at the head and none at the"
                        + " merge-base: taken as an index difference, not signalled");
                continue;
            }
            for (EntryPointFact e : group.getValue()) {
                Optional<SymbolFact> symbol =
                        context.head().facts().symbol(context.head().commit(), e.symbol());
                notes.add(context.signal(
                        kind(),
                        Optional.of(e.symbol()),
                        symbol.map(s -> s.location().path()),
                        symbol.map(s -> OptionalInt.of(s.namePosition().line())).orElse(OptionalInt.empty()),
                        "new entry point " + Quote.of(e.displayName()) + " ("
                                + e.kind().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                                + "): check who may call it and that it checks their authorisation"));
            }
        }
        return notes.detection();
    }

    /** What an entry point serves, the same across the sides while it serves the same thing. */
    static String key(EntryPointFact e) {
        Map<String, String> d = e.detail();
        return switch (e.kind()) {
            case GRAPHQL_QUERY, GRAPHQL_MUTATION, GRAPHQL_FIELD ->
                d.containsKey("type") && d.containsKey("field")
                        ? "graphql " + d.get("type") + "." + d.get("field")
                        : "graphql " + e.displayName();
            case REST ->
                d.containsKey("verb") && d.containsKey("path")
                        ? "rest " + d.get("verb") + " " + d.get("path")
                        : "rest " + e.displayName();
            case BACKGROUND -> "background " + e.displayName();
            default -> e.kind() + " " + e.symbol();
        };
    }
}
