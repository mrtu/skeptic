package dev.joao.skeptic.findings.annotation;

import static dev.joao.skeptic.findings.annotation.AnnotationFixture.A;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.anchor;

import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;
import java.util.List;

class FindingAnnotationsContractTest extends AnnotationProviderContract {

    @Override
    protected AnnotationProvider create() {
        return FindingAnnotationsTest.provider(
                FindingAnnotationsTest.views(),
                List.of(FindingAnnotationsTest.evidence(
                        "01JF00000000000000000000E1",
                        FindingAnnotationsTest.KEY_1,
                        List.of(anchor("head", A, Side.HEAD, 2, 3, AnchorRole.RELATED)),
                        List.of())));
    }

    @Override
    protected AnnotationQuery query() {
        return AnnotationFixture.at("head2");
    }
}
