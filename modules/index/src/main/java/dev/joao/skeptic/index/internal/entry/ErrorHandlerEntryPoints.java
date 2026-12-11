package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;

/**
 * Error handlers (DESIGN §9.5): {@code @ExceptionHandler} methods of a {@code @ControllerAdvice} or
 * {@code @RestControllerAdvice} class. The exceptions are the annotation's classes, or else the method's
 * {@code Throwable} parameters. Cross-cutting: a handler serves every request that throws them.
 */
final class ErrorHandlerEntryPoints implements UnitVisitor {

    private static final Set<String> ADVICE = Set.of("ControllerAdvice", "RestControllerAdvice");

    @Override
    public void visit(UnitContext context) {
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(TypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null && Ast.annotated(node.modifiers(), ADVICE)) {
                    SymbolIds.type(binding).ifPresent(classId -> advice(context, node, classId));
                }
                return true;
            }
        });
    }

    private static void advice(UnitContext context, TypeDeclaration type, String classId) {
        for (MethodDeclaration method : type.getMethods()) {
            Optional<Annotation> handler = Ast.annotation(method.modifiers(), "ExceptionHandler"::equals);
            IMethodBinding binding = method.resolveBinding();
            if (handler.isEmpty() || binding == null) {
                continue;
            }
            SymbolIds.method(binding)
                    .ifPresent(id -> context.sink()
                            .entryPoint(new EntryPointFact(
                                    SymbolId.of(id),
                                    EntryPointKind.ERROR_HANDLER,
                                    "Error handler " + Ast.shortMethod(id),
                                    true,
                                    Map.of(
                                            EntryDetail.CLASS, classId,
                                            EntryDetail.EXCEPTION, String.join(",", exceptions(handler.get(), binding)),
                                            EntryDetail.AT, Ast.at(context, method)))));
        }
    }

    static List<String> exceptions(Annotation handler, IMethodBinding method) {
        List<String> exceptions = new ArrayList<>();
        for (Expression value : Ast.values(handler, "value")) {
            Ast.classLiteral(value).ifPresent(exceptions::add);
        }
        if (exceptions.isEmpty()) {
            for (ITypeBinding parameter : method.getParameterTypes()) {
                if (Ast.hasSupertype(parameter, t -> t.getQualifiedName().equals("java.lang.Throwable"))) {
                    SymbolIds.type(parameter).ifPresent(exceptions::add);
                }
            }
        }
        return exceptions;
    }
}
