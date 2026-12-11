package dev.joao.skeptic.findings.annotation;

import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;
import java.util.Optional;

class HintAnnotationsContractTest extends AnnotationProviderContract {

    @Override
    protected AnnotationProvider create() {
        return HintAnnotationsTest.provider(HintAnnotationsTest.hints(), (pr, head) -> Optional.empty());
    }

    @Override
    protected AnnotationQuery query() {
        return AnnotationFixture.at("head");
    }
}
