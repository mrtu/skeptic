package dev.joao.skeptic.workflows.annotation;

import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;

class ThreadAnnotationsContractTest extends AnnotationProviderContract {

    @Override
    protected AnnotationProvider create() {
        return ThreadAnnotationsTest.provider();
    }

    @Override
    protected AnnotationQuery query() {
        return ThreadAnnotationsTest.at(ThreadAnnotationsTest.SYNCED);
    }
}
