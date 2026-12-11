package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.TestAnnotations;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.Map;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;

/**
 * Test methods (DESIGN §9.5), for test reachability: methods carrying a test annotation as
 * {@link TestAnnotations} counts them, so the index agrees with the annotation fallback. Displayed as
 * {@code Test XTest#case}.
 */
final class TestEntryPoints implements UnitVisitor {

    @Override
    public void visit(UnitContext context) {
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration node) {
                IMethodBinding binding = node.resolveBinding();
                if (binding != null
                        && Ast.annotation(node.modifiers(), TestAnnotations::isTestAnnotation)
                                .isPresent()) {
                    SymbolIds.method(binding)
                            .ifPresent(id -> context.sink()
                                    .entryPoint(new EntryPointFact(
                                            SymbolId.of(id),
                                            EntryPointKind.TEST,
                                            "Test " + Ast.shortMethod(id),
                                            false,
                                            Map.of(EntryDetail.AT, Ast.at(context, node)))));
                }
                return true;
            }
        });
    }
}
