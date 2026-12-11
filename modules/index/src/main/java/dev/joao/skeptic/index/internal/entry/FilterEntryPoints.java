package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.TypeDeclaration;

/**
 * Servlet filters (DESIGN §9.5): every concrete class that is a subtype of a servlet {@code Filter}
 * ({@code jakarta.servlet.Filter}, {@code javax.servlet.Filter}), so {@code OncePerRequestFilter} subclasses count.
 * The symbol is the nearest {@code doFilterInternal}, or else {@code doFilter}. Cross-cutting: a filter runs for
 * every matching request.
 */
final class FilterEntryPoints implements UnitVisitor {

    @Override
    public void visit(UnitContext context) {
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(TypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null
                        && Ast.isConcreteClass(binding)
                        && Ast.hasSupertype(binding, FilterEntryPoints::isFilter)) {
                    filter(context, node, binding);
                }
                return true;
            }
        });
    }

    static boolean isFilter(ITypeBinding type) {
        return type.isInterface()
                && type.getName().equals("Filter")
                && type.getErasure().getQualifiedName().endsWith("servlet.Filter");
    }

    private static void filter(UnitContext context, TypeDeclaration node, ITypeBinding binding) {
        Optional<String> classId = SymbolIds.type(binding);
        Optional<String> method = Ast.concreteMethod(binding, "doFilterInternal", 3)
                .or(() -> Ast.concreteMethod(binding, "doFilter", 3))
                .flatMap(SymbolIds::method);
        if (classId.isEmpty() || method.isEmpty()) {
            return;
        }
        context.sink()
                .entryPoint(new EntryPointFact(
                        SymbolId.of(method.get()),
                        EntryPointKind.SERVLET_FILTER,
                        "Filter " + node.getName().getIdentifier() + " (every matching request)",
                        true,
                        Map.of(EntryDetail.CLASS, classId.get(), EntryDetail.AT, Ast.at(context, node.getName()))));
    }
}
