package dev.joao.skeptic.index.internal.extract;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import java.util.Map;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;

/**
 * Process entry points (DESIGN §9.5): {@code public static void main(String[])}, displayed as "Main {@code X}". The
 * first {@link UnitVisitor}, and the example IDX-2 follows for the other kinds.
 */
final class MainEntryPoints implements UnitVisitor {

    @Override
    public void visit(UnitContext context) {
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration node) {
                IMethodBinding binding = node.resolveBinding();
                if (binding != null && isMain(binding)) {
                    SymbolIds.method(binding).ifPresent(id -> {
                        ITypeBinding owner = binding.getDeclaringClass();
                        context.sink()
                                .entryPoint(new EntryPointFact(
                                        SymbolId.of(id),
                                        EntryPointKind.MAIN,
                                        "Main " + owner.getName(),
                                        false,
                                        Map.of(
                                                EntryDetail.AT,
                                                context.path().value() + ":"
                                                        + context.line(
                                                                node.getName().getStartPosition()))));
                    });
                }
                return true;
            }
        });
    }

    static boolean isMain(IMethodBinding method) {
        int modifiers = method.getModifiers();
        if (!"main".equals(method.getName())
                || !Modifier.isPublic(modifiers)
                || !Modifier.isStatic(modifiers)
                || !"void".equals(method.getReturnType().getName())) {
            return false;
        }
        ITypeBinding[] parameters = method.getParameterTypes();
        return parameters.length == 1
                && parameters[0].isArray()
                && parameters[0].getDimensions() == 1
                && "java.lang.String".equals(parameters[0].getElementType().getQualifiedName());
    }
}
