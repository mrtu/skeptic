package dev.joao.skeptic.app.api.annotations;

import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import java.util.Set;

/**
 * A store the page lists but does not read yet (graph notes and the explanation's stage notes, REF-4): always
 * {@link AnnotationBatch.State#NOT_RUN} with the reason, so a client never reads its kinds' silence as none.
 */
public record NotServed(String name, Set<AnnotationKind> kinds, String why) implements AnnotationProvider {

    public NotServed {
        kinds = Set.copyOf(kinds);
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        return AnnotationBatch.empty(AnnotationBatch.State.NOT_RUN, why);
    }
}
