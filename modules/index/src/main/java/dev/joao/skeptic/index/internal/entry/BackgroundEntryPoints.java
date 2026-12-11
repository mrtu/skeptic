package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;

/**
 * Background work (DESIGN §9.5): lambdas, method references and anonymous or named runnables passed to
 * {@code schedule*}, {@code submit} or {@code execute} on an executor ({@code java.util.concurrent.Executor} and its
 * subtypes, Spring's {@code TaskScheduler} and {@code TaskExecutor}), or to {@code new Thread(...)}. The symbol is
 * the code that runs, a lambda by its id. {@code @Scheduled} methods count too, though netspring has none.
 */
final class BackgroundEntryPoints implements UnitVisitor {

    private static final Set<String> EXECUTOR_METHODS =
            Set.of("schedule", "scheduleAtFixedRate", "scheduleWithFixedDelay", "submit", "execute");

    private static final Set<String> SPRING_EXECUTORS = Set.of("TaskScheduler", "TaskExecutor");

    private static final List<String> TASK_METHODS = List.of("run", "call");

    static final String THREAD = "new Thread";
    static final String SCHEDULED = "@Scheduled";

    @Override
    public void visit(UnitContext context) {
        Functions functions = new Functions(context.unit());
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodInvocation node) {
                String name = node.getName().getIdentifier();
                Expression receiver = node.getExpression();
                if (EXECUTOR_METHODS.contains(name) && receiver != null) {
                    ITypeBinding type = receiver.resolveTypeBinding();
                    if (type != null && isExecutor(type)) {
                        task(node.arguments())
                                .flatMap(t -> functions.symbol(t, TASK_METHODS))
                                .ifPresent(symbol -> record(
                                        context,
                                        node.getName(),
                                        symbol,
                                        type.getErasure().getName() + "#" + name,
                                        (name.startsWith("schedule") ? "Scheduled task in " : "Background task in ")
                                                + Ast.enclosingLabel(node)));
                    }
                }
                return true;
            }

            @Override
            public boolean visit(ClassInstanceCreation node) {
                ITypeBinding type = node.resolveTypeBinding();
                if (type != null && isThread(type)) {
                    Optional<String> symbol = node.getAnonymousClassDeclaration() != null
                            ? functions.symbol(node, List.of("run"))
                            : task(node.arguments()).flatMap(t -> functions.symbol(t, TASK_METHODS));
                    symbol.ifPresent(s -> record(context, node, s, THREAD, "Thread in " + Ast.enclosingLabel(node)));
                }
                return true;
            }

            @Override
            public boolean visit(MethodDeclaration node) {
                IMethodBinding binding = node.resolveBinding();
                if (binding != null && Ast.annotated(node.modifiers(), Set.of("Scheduled"))) {
                    SymbolIds.method(binding)
                            .ifPresent(id -> record(
                                    context, node.getName(), id, SCHEDULED, "Scheduled task " + Ast.shortMethod(id)));
                }
                return true;
            }
        });
    }

    private static void record(UnitContext context, ASTNode at, String symbol, String scheduler, String display) {
        context.sink()
                .entryPoint(new EntryPointFact(
                        SymbolId.of(symbol),
                        EntryPointKind.BACKGROUND,
                        display,
                        false,
                        Map.of(EntryDetail.SCHEDULER, scheduler, EntryDetail.AT, Ast.at(context, at))));
    }

    /** The first argument that is a lambda, a method reference or a class instance. */
    private static Optional<Expression> task(List<?> arguments) {
        for (Object argument : arguments) {
            if (argument instanceof Expression expression && Functions.isFunctionLiteral(expression)) {
                return Optional.of(expression);
            }
        }
        return Optional.empty();
    }

    static boolean isExecutor(ITypeBinding type) {
        return Ast.hasSupertype(
                type,
                t -> t.getQualifiedName().equals("java.util.concurrent.Executor")
                        || SPRING_EXECUTORS.contains(t.getName()));
    }

    static boolean isThread(ITypeBinding type) {
        ITypeBinding t = type.isAnonymous() ? type.getSuperclass() : type;
        return t != null && t.getErasure().getQualifiedName().equals("java.lang.Thread");
    }
}
