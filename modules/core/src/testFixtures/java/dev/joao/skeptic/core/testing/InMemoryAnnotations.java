package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * An {@link AnnotationProvider} over annotations held in memory, per PR and in the order added. {@link #turn} makes it
 * answer {@code OFF}, {@code NOT_RUN} or {@code FAILED}, and {@link #failWith} makes it throw, as a broken store would.
 */
public final class InMemoryAnnotations implements AnnotationProvider {
    private final String name;
    private final Set<AnnotationKind> kinds;
    private final Map<PrNumber, Map<String, Annotation>> byPr = new LinkedHashMap<>();
    private AnnotationBatch.State state = AnnotationBatch.State.OK;
    private String detail = "";
    private Optional<RuntimeException> failure = Optional.empty();

    public InMemoryAnnotations(String name, Set<AnnotationKind> kinds) {
        Checks.require(!kinds.isEmpty(), "a provider serves a kind");
        this.name = name;
        this.kinds = Set.copyOf(EnumSet.copyOf(kinds));
    }

    /** A provider of every kind. */
    public static InMemoryAnnotations ofEveryKind(String name) {
        return new InMemoryAnnotations(name, EnumSet.allOf(AnnotationKind.class));
    }

    /** Adds or replaces (by id) an annotation on a PR. */
    public synchronized InMemoryAnnotations add(PrNumber pr, Annotation annotation) {
        Checks.require(
                kinds.contains(annotation.kind()),
                name + " does not serve " + annotation.kind().key());
        byPr.computeIfAbsent(pr, p -> new LinkedHashMap<>()).put(annotation.id(), annotation);
        return this;
    }

    /** Answers every query with an empty batch in this state, or reads again with {@code OK}. */
    public synchronized InMemoryAnnotations turn(AnnotationBatch.State newState, String why) {
        this.state = newState;
        this.detail = why;
        return this;
    }

    /** Throws {@code e} on every query. */
    public synchronized InMemoryAnnotations failWith(RuntimeException e) {
        this.failure = Optional.of(e);
        return this;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return kinds;
    }

    @Override
    public synchronized AnnotationBatch annotations(AnnotationQuery query) {
        if (failure.isPresent()) {
            throw failure.get();
        }
        if (state != AnnotationBatch.State.OK) {
            return AnnotationBatch.empty(state, detail);
        }
        List<Annotation> out = new ArrayList<>();
        for (Annotation a : byPr.getOrDefault(query.pr(), Map.of()).values()) {
            if (query.wants(a)) {
                out.add(a);
            }
        }
        return AnnotationBatch.ok(out);
    }
}
