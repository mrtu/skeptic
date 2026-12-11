package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.index.internal.extract.SymbolIds;
import java.util.List;
import java.util.Optional;
import org.eclipse.jdt.core.dom.AnonymousClassDeclaration;
import org.eclipse.jdt.core.dom.CastExpression;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.LambdaExpression;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodReference;
import org.eclipse.jdt.core.dom.ParenthesizedExpression;
import org.jspecify.annotations.Nullable;

/**
 * The code a functional value runs: a method reference's method, a lambda, or the named method of an anonymous or
 * named class instance ({@code run} for a {@code Runnable}, {@code get} for a GraphQL {@code DataFetcher}).
 */
final class Functions {

    private final CompilationUnit unit;
    private @Nullable LambdaIds lambdaIds;

    Functions(CompilationUnit unit) {
        this.unit = unit;
    }

    /** True for a lambda, a method reference or a class instance creation. */
    static boolean isFunctionLiteral(Expression expression) {
        Expression inner = unwrap(expression);
        return inner instanceof LambdaExpression
                || inner instanceof MethodReference
                || inner instanceof ClassInstanceCreation;
    }

    static Expression unwrap(Expression expression) {
        Expression e = expression;
        while (true) {
            if (e instanceof ParenthesizedExpression p) {
                e = p.getExpression();
            } else if (e instanceof CastExpression c) {
                e = c.getExpression();
            } else {
                return e;
            }
        }
    }

    /**
     * The symbol a function literal runs. For a class instance, the method named in {@code methods} with no more
     * than one parameter, declared in the anonymous body or found up the named class.
     */
    Optional<String> symbol(Expression expression, List<String> methods) {
        return switch (unwrap(expression)) {
            case LambdaExpression lambda -> lambdaIds().id(lambda);
            case MethodReference reference ->
                Optional.ofNullable(reference.resolveMethodBinding()).flatMap(SymbolIds::method);
            case ClassInstanceCreation creation -> instanceMethod(creation, methods);
            default -> Optional.empty();
        };
    }

    private Optional<String> instanceMethod(ClassInstanceCreation creation, List<String> methods) {
        AnonymousClassDeclaration body = creation.getAnonymousClassDeclaration();
        if (body != null) {
            for (Object declaration : body.bodyDeclarations()) {
                if (declaration instanceof MethodDeclaration method
                        && methods.contains(method.getName().getIdentifier())
                        && method.parameters().size() <= 1) {
                    IMethodBinding binding = method.resolveBinding();
                    if (binding != null) {
                        return SymbolIds.method(binding);
                    }
                }
            }
            return Optional.empty();
        }
        ITypeBinding type = creation.resolveTypeBinding();
        if (type == null) {
            return Optional.empty();
        }
        for (String name : methods) {
            for (int parameters = 0; parameters <= 1; parameters++) {
                Optional<String> found =
                        Ast.concreteMethod(type, name, parameters).flatMap(SymbolIds::method);
                if (found.isPresent()) {
                    return found;
                }
            }
        }
        return Optional.empty();
    }

    private LambdaIds lambdaIds() {
        LambdaIds ids = lambdaIds;
        if (ids == null) {
            ids = LambdaIds.of(unit);
            lambdaIds = ids;
        }
        return ids;
    }
}
