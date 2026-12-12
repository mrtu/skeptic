package dev.joao.skeptic.findings.annotation;

import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;

class GraphNoteAnnotationsContractTest extends AnnotationProviderContract {

    @Override
    protected AnnotationProvider create() {
        return GraphNoteAnnotationsTest.provider(GraphNoteAnnotationsTest.notes());
    }

    @Override
    protected AnnotationQuery query() {
        return AnnotationFixture.at("head");
    }
}
