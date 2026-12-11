package dev.joao.skeptic.index.internal.entry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Assignment;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldAccess;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.SuperFieldAccess;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;

/**
 * What one unit assigns to its variables and which of its methods it calls, so a value can be followed through
 * locals, fields and helper methods of the same unit (S6b). Built in one pass, only for units that need it.
 */
final class UnitValues {

    private final CompilationUnit unit;
    private final Map<String, List<Expression>> assigned = new HashMap<>();
    private final Map<String, List<MethodInvocation>> calls = new HashMap<>();

    private UnitValues(CompilationUnit unit) {
        this.unit = unit;
    }

    static UnitValues of(CompilationUnit unit) {
        UnitValues values = new UnitValues(unit);
        unit.accept(values.new Collector());
        return values;
    }

    CompilationUnit unit() {
        return unit;
    }

    /** The variable an expression names: a local, a parameter or a field. */
    static Optional<IVariableBinding> variable(Expression expression) {
        IBinding binding = switch (expression) {
            case Name name -> name.resolveBinding();
            case FieldAccess access -> access.resolveFieldBinding();
            case SuperFieldAccess access -> access.resolveFieldBinding();
            default -> null;
        };
        return binding instanceof IVariableBinding variable
                ? Optional.of(variable.getVariableDeclaration())
                : Optional.empty();
    }

    /** Every value assigned to a variable in this unit, its initializer included, in source order. */
    List<Expression> valuesOf(IVariableBinding variable) {
        return assigned.getOrDefault(variable.getVariableDeclaration().getKey(), List.of());
    }

    /**
     * The values a variable may hold where {@code use} reads it: every value of a field, and for a local the last
     * one assigned before the use in source order, or all of them when none comes before.
     */
    List<Expression> valuesAt(IVariableBinding variable, ASTNode use) {
        List<Expression> values = valuesOf(variable);
        if (variable.isField() || values.size() < 2) {
            return values;
        }
        return values.stream()
                .filter(v -> v.getStartPosition() < use.getStartPosition())
                .max(Comparator.comparingInt(ASTNode::getStartPosition))
                .map(List::of)
                .orElse(values);
    }

    /** The calls to a method made in this unit. */
    List<MethodInvocation> callsTo(IMethodBinding method) {
        return calls.getOrDefault(method.getMethodDeclaration().getKey(), List.of());
    }

    private final class Collector extends ASTVisitor {
        Collector() {
            super(false);
        }

        @Override
        public boolean visit(VariableDeclarationFragment node) {
            Expression initializer = node.getInitializer();
            IVariableBinding binding = node.resolveBinding();
            if (initializer != null && binding != null) {
                add(binding, initializer);
            }
            return true;
        }

        @Override
        public boolean visit(Assignment node) {
            if (node.getOperator() == Assignment.Operator.ASSIGN) {
                variable(node.getLeftHandSide()).ifPresent(v -> add(v, node.getRightHandSide()));
            }
            return true;
        }

        @Override
        public boolean visit(MethodInvocation node) {
            IMethodBinding binding = node.resolveMethodBinding();
            if (binding != null) {
                calls.computeIfAbsent(binding.getMethodDeclaration().getKey(), k -> new ArrayList<>())
                        .add(node);
            }
            return true;
        }

        private void add(IVariableBinding variable, Expression value) {
            assigned.computeIfAbsent(variable.getVariableDeclaration().getKey(), k -> new ArrayList<>())
                    .add(value);
        }
    }
}
