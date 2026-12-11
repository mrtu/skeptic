package dev.joao.skeptic.analyse.annotation;

import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;

class PlanAnnotationsContractTest extends AnnotationProviderContract {

    @Override
    protected AnnotationProvider create() {
        return PlanAnnotationsTest.provider();
    }

    @Override
    protected AnnotationQuery query() {
        return PlanAnnotationsTest.at(PlanAnnotationsTest.HEAD);
    }
}
