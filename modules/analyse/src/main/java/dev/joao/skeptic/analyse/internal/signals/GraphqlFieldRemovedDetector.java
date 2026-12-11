package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code graphql-field-removed}: a field of an object, interface or input type that the PR's schema files (the rules'
 * {@code schemaFiles}) declare at the merge-base and none of them declares at the head. A field moved between two
 * changed files is not removed. When a changed schema file can't be read or parsed at the head, no removal is judged.
 * The signal names the merge-base file and has no line. Diff only.
 */
public final class GraphqlFieldRemovedDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.GRAPHQL_FIELD_REMOVED;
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
        if (!head.complete()) {
            notes.add("removed fields not judged: a changed schema file was not read at the head");
            return notes.detection();
        }
        for (Map.Entry<String, SchemaFields.Field> field : base.fields().entrySet()) {
            if (head.fields().containsKey(field.getKey())) {
                continue;
            }
            notes.add(context.signal(
                    kind(),
                    Optional.empty(),
                    Optional.of(field.getValue().path()),
                    OptionalInt.empty(),
                    "GraphQL field " + Quote.of(field.getKey()) + " removed (line "
                            + field.getValue().line() + " at the merge-base): check that no client still asks for it"));
        }
        return notes.detection();
    }
}
