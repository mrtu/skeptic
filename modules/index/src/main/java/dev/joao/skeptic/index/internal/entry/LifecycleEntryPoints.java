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
import java.util.Set;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodDeclaration;

/**
 * Lifecycle callbacks (DESIGN §9.5): {@code @PostConstruct} and {@code @PreDestroy} methods, and the overrides of
 * {@code InitializingBean#afterPropertiesSet}, {@code DisposableBean#destroy} and {@code SmartLifecycle} {@code start}
 * and {@code stop}. Displayed as {@code Startup X#init} or {@code Shutdown X#close}.
 */
final class LifecycleEntryPoints implements UnitVisitor {

    static final String STARTUP = "startup";
    static final String SHUTDOWN = "shutdown";

    @Override
    public void visit(UnitContext context) {
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration node) {
                IMethodBinding binding = node.resolveBinding();
                if (binding != null) {
                    phase(node, binding)
                            .ifPresent(phase -> SymbolIds.method(binding)
                                    .ifPresent(id -> context.sink()
                                            .entryPoint(new EntryPointFact(
                                                    SymbolId.of(id),
                                                    EntryPointKind.LIFECYCLE,
                                                    (phase.equals(STARTUP) ? "Startup " : "Shutdown ")
                                                            + Ast.shortMethod(id),
                                                    false,
                                                    Map.of(
                                                            EntryDetail.PHASE,
                                                            phase,
                                                            EntryDetail.AT,
                                                            Ast.at(context, node))))));
                }
                return true;
            }
        });
    }

    static Optional<String> phase(MethodDeclaration node, IMethodBinding binding) {
        if (Ast.annotated(node.modifiers(), Set.of("PostConstruct"))) {
            return Optional.of(STARTUP);
        }
        if (Ast.annotated(node.modifiers(), Set.of("PreDestroy"))) {
            return Optional.of(SHUTDOWN);
        }
        ITypeBinding owner = binding.getDeclaringClass();
        if (binding.getParameterTypes().length != 0 || owner == null || !owner.isClass()) {
            return Optional.empty();
        }
        return switch (binding.getName()) {
            case "afterPropertiesSet" -> implementing(owner, "InitializingBean", STARTUP);
            case "destroy" -> implementing(owner, "DisposableBean", SHUTDOWN);
            case "start" -> implementing(owner, "SmartLifecycle", STARTUP);
            case "stop" -> implementing(owner, "SmartLifecycle", SHUTDOWN);
            default -> Optional.empty();
        };
    }

    private static Optional<String> implementing(ITypeBinding owner, String type, String phase) {
        return Ast.hasSupertype(owner, Ast.named(Set.of(type))) ? Optional.of(phase) : Optional.empty();
    }
}
