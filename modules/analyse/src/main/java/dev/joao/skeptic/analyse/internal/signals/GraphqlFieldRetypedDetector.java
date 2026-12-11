package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.internal.signals.SchemaFields.Argument;
import dev.joao.skeptic.analyse.internal.signals.SchemaFields.Field;
import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code graphql-field-retyped}: a field the PR's schema files declare at both sides whose type changed, or whose
 * arguments changed in a way a client notices: an argument's type changed, an argument removed, or a non-null argument
 * without a default added. Diff only.
 */
public final class GraphqlFieldRetypedDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.GRAPHQL_FIELD_RETYPED;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.NONE;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        SchemaFields.Side base = SchemaFields.of(context, sources, notes, false);
        if (base.fields().isEmpty()) {
            return notes.detection();
        }
        SchemaFields.Side head = SchemaFields.of(context, sources, notes, true);
        for (Map.Entry<String, Field> entry : head.fields().entrySet()) {
            Field before = base.fields().get(entry.getKey());
            if (before == null) {
                continue;
            }
            Field after = entry.getValue();
            List<String> changes = new ArrayList<>();
            if (!before.type().equals(after.type())) {
                changes.add("type " + Quote.of(before.type()) + " is now " + Quote.of(after.type()));
            }
            changes.addAll(argumentChanges(before.arguments(), after.arguments()));
            if (changes.isEmpty()) {
                continue;
            }
            notes.add(context.signal(
                    kind(),
                    Optional.empty(),
                    Optional.of(after.path()),
                    after.line() > 0 ? OptionalInt.of(after.line()) : OptionalInt.empty(),
                    "GraphQL field " + Quote.of(entry.getKey()) + " changed: " + String.join(", ", changes)
                            + ": check that existing clients still work"));
        }
        return notes.detection();
    }

    private static List<String> argumentChanges(Map<String, Argument> before, Map<String, Argument> after) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Argument> b : before.entrySet()) {
            Argument a = after.get(b.getKey());
            if (a == null) {
                out.add("argument " + Quote.of(b.getKey()) + " removed");
            } else if (!a.type().equals(b.getValue().type())) {
                out.add("argument " + Quote.of(b.getKey()) + " type "
                        + Quote.of(b.getValue().type()) + " is now " + Quote.of(a.type()));
            }
        }
        for (Map.Entry<String, Argument> a : after.entrySet()) {
            if (!before.containsKey(a.getKey())
                    && a.getValue().type().endsWith("!")
                    && !a.getValue().defaulted()) {
                out.add("required argument " + Quote.of(a.getKey()) + " added");
            }
        }
        return out;
    }
}
