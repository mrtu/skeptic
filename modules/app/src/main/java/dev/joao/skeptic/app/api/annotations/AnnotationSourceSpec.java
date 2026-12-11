package dev.joao.skeptic.app.api.annotations;

import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;

/**
 * One provider of the annotation page and how to tell whether what it would serve changed: a token over its store
 * (the findings' change log, the hints' newest id, the snapshot's time, the plan's time, the overlay's commit). The
 * page's {@code ETag} and the re-map cache are keyed by it.
 */
public record AnnotationSourceSpec(AnnotationProvider provider, Versioned version) {

    /** A token that changes whenever what the provider serves for a PR at a head may have. */
    @FunctionalInterface
    public interface Versioned {
        String of(PrNumber pr, CommitSha head);
    }
}
