package dev.joao.skeptic.overlay.annotation;

import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;
import java.time.Instant;
import java.util.Optional;

class OverlayAnnotationsContractTest extends AnnotationProviderContract {

    @Override
    protected AnnotationProvider create() {
        return OverlayAnnotationsTest.provider(Optional.of(Instant.parse("2026-12-11T09:00:00Z")));
    }

    @Override
    protected AnnotationQuery query() {
        return OverlayAnnotationsTest.query();
    }
}
