package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AnonymousClassDeclaration;
import org.eclipse.jdt.core.dom.Assignment;
import org.eclipse.jdt.core.dom.ConditionalExpression;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldAccess;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.LambdaExpression;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.SuperFieldAccess;
import org.eclipse.jdt.core.dom.TypeDeclarationStatement;
import org.eclipse.jdt.core.dom.VariableDeclaration;

/**
 * GraphQL fetchers (DESIGN §9.5): each {@code .dataFetcher("<field>", expr)} on a wiring builder, under the type
 * named by the {@code newTypeWiring("<Type>")} the builder came from. {@code Query} gives
 * {@link EntryPointKind#GRAPHQL_QUERY}, {@code Mutation} {@link EntryPointKind#GRAPHQL_MUTATION} and any other type
 * {@link EntryPointKind#GRAPHQL_FIELD}.
 *
 * <p>The builder is followed back to its {@code newTypeWiring} (S6b) through fluent chains, local variables (the
 * last assignment before the use), fields (every value assigned in the unit), parameters of helper methods (every
 * call in the unit, so a helper called for two types registers under both), helper methods returning a builder, and
 * lambda parameters of {@code type("<Type>", b -> ...)} and {@code newTypeWiring("<Type>", b -> ...)}.
 *
 * <p>The resolver is the method {@code expr} references, through wrappers: a call with a functional argument, such
 * as {@code sync(this::m)}, wraps it and is named by {@link EntryDetail#WRAPPER}. A call without one, such as
 * {@code commonFetchers_.org(Experiment.class)}, is a factory: the factory method is the symbol and
 * {@link EntryDetail#VIA}, one row per field bound through it. A lambda is its own symbol.
 *
 * <p>A registration whose field name is not a constant, whose type or resolver can't be found, is a note, never a
 * failure.
 */
final class GraphQlEntryPoints implements UnitVisitor {

    /** How far a value is followed. */
    static final int MAX_DEPTH = 24;

    /** Builder methods returning the builder itself, for receivers JDT could not bind. */
    private static final Set<String> FLUENT = Set.of(
            "dataFetcher", "dataFetchers", "defaultDataFetcher", "typeResolver", "enumValues", "fieldVisibility");

    private static final List<String> FETCHER_METHODS = List.of("get");

    private final EntryNotes notes;

    GraphQlEntryPoints(EntryNotes notes) {
        this.notes = notes;
    }

    @Override
    public void visit(UnitContext context) {
        List<MethodInvocation> registrations = new ArrayList<>();
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodInvocation node) {
                if (node.getName().getIdentifier().equals("dataFetcher")
                        && node.arguments().size() == 2) {
                    registrations.add(node);
                }
                return true;
            }
        });
        if (registrations.isEmpty()) {
            return;
        }
        // In source order: a chain's last call encloses the earlier ones, so the visit meets it first
        registrations.sort(Comparator.comparingInt(r -> r.getName().getStartPosition()));
        Tracker tracker = new Tracker(UnitValues.of(context.unit()), new Functions(context.unit()));
        for (MethodInvocation registration : registrations) {
            record(context, tracker, registration);
        }
    }

    private void record(UnitContext context, Tracker tracker, MethodInvocation registration) {
        String at = Ast.at(context, registration.getName());
        Expression fieldArgument = (Expression) registration.arguments().get(0);
        Optional<String> field = Ast.stringConstant(fieldArgument);
        if (field.isEmpty()) {
            notes.add(at + ": a dataFetcher with a computed field name, not recorded.");
            return;
        }
        Expression receiver = registration.getExpression();
        Set<String> types = receiver == null ? Set.of() : tracker.types(receiver);
        if (types.isEmpty()) {
            notes.add(at + ": no newTypeWiring found for dataFetcher \"" + field.get() + "\", not recorded.");
            return;
        }
        Optional<Fetcher> fetcher =
                tracker.fetcher((Expression) registration.arguments().get(1));
        if (fetcher.isEmpty()) {
            notes.add(at + ": no resolver found for dataFetcher \"" + field.get() + "\", not recorded.");
            return;
        }
        for (String type : new TreeSet<>(types)) {
            context.sink().entryPoint(fact(type, field.get(), fetcher.get(), at));
        }
    }

    static EntryPointFact fact(String type, String field, Fetcher fetcher, String at) {
        Map<String, String> detail = new LinkedHashMap<>();
        detail.put(EntryDetail.TYPE, type);
        detail.put(EntryDetail.FIELD, field);
        detail.put(EntryDetail.AT, at);
        fetcher.wrapper().ifPresent(w -> detail.put(EntryDetail.WRAPPER, w));
        fetcher.via().ifPresent(v -> detail.put(EntryDetail.VIA, v));
        String via = fetcher.via().map(v -> " (via " + Ast.shortMethod(v) + ")").orElse("");
        EntryPointKind kind;
        String display;
        switch (type) {
            case "Query" -> {
                kind = EntryPointKind.GRAPHQL_QUERY;
                display = "GraphQL query " + field + via;
            }
            case "Mutation" -> {
                kind = EntryPointKind.GRAPHQL_MUTATION;
                display = "GraphQL mutation " + field + via;
            }
            default -> {
                kind = EntryPointKind.GRAPHQL_FIELD;
                display = "GraphQL field " + type + "." + field + via;
            }
        }
        return new EntryPointFact(SymbolId.of(fetcher.symbol()), kind, display, false, detail);
    }

    /** A resolved fetcher: the symbol that runs, the outermost wrapper and the factory it was made by. */
    record Fetcher(String symbol, Optional<String> wrapper, Optional<String> via) {
        Fetcher wrappedBy(String method) {
            return new Fetcher(symbol, Optional.of(method), via);
        }
    }

    /** Follows values within one unit. Each search is bounded by {@link #MAX_DEPTH} and never revisits a node. */
    private static final class Tracker {
        private final UnitValues values;
        private final Functions functions;

        Tracker(UnitValues values, Functions functions) {
            this.values = values;
            this.functions = functions;
        }

        Set<String> types(Expression builder) {
            return types(builder, 0, new HashSet<>());
        }

        Optional<Fetcher> fetcher(Expression expression) {
            return fetcher(expression, 0, new HashSet<>());
        }

        // The type a builder was made for

        private Set<String> types(Expression expression, int depth, Set<ASTNode> active) {
            Expression e = Functions.unwrap(expression);
            if (depth > MAX_DEPTH || !active.add(e)) {
                return Set.of();
            }
            try {
                return switch (e) {
                    case ConditionalExpression c ->
                        union(
                                types(c.getThenExpression(), depth + 1, active),
                                types(c.getElseExpression(), depth + 1, active));
                    case Assignment a -> types(a.getRightHandSide(), depth + 1, active);
                    case MethodInvocation m -> invocationTypes(m, depth, active);
                    case Name n -> variableTypes(n, depth, active);
                    case FieldAccess f -> variableTypes(f, depth, active);
                    case SuperFieldAccess f -> variableTypes(f, depth, active);
                    default -> Set.of();
                };
            } finally {
                active.remove(e);
            }
        }

        private Set<String> invocationTypes(MethodInvocation m, int depth, Set<ASTNode> active) {
            String name = m.getName().getIdentifier();
            if (name.equals("newTypeWiring") && !m.arguments().isEmpty()) {
                return Ast.stringConstant((Expression) m.arguments().get(0))
                        .map(Set::of)
                        .orElse(Set.of());
            }
            Expression receiver = m.getExpression();
            if (receiver != null && fluent(m, receiver)) {
                return types(receiver, depth + 1, active);
            }
            // A helper of this unit returning a builder
            IMethodBinding binding = m.resolveMethodBinding();
            if (binding != null
                    && values.unit()
                                    .findDeclaringNode(
                                            binding.getMethodDeclaration().getKey())
                            instanceof MethodDeclaration helper
                    && helper.getBody() != null) {
                Set<String> found = new HashSet<>();
                for (Expression returned : returns(helper)) {
                    found.addAll(types(returned, depth + 1, active));
                }
                return found;
            }
            return Set.of();
        }

        private static boolean fluent(MethodInvocation m, Expression receiver) {
            IMethodBinding binding = m.resolveMethodBinding();
            ITypeBinding receiverType = receiver.resolveTypeBinding();
            if (binding == null || receiverType == null) {
                return FLUENT.contains(m.getName().getIdentifier());
            }
            return !Modifier.isStatic(binding.getModifiers())
                    && binding.getReturnType().getErasure().isEqualTo(receiverType.getErasure());
        }

        private Set<String> variableTypes(Expression use, int depth, Set<ASTNode> active) {
            Optional<IVariableBinding> variable = UnitValues.variable(use);
            if (variable.isEmpty()) {
                return Set.of();
            }
            IVariableBinding v = variable.get();
            if (v.isParameter()) {
                return parameterTypes(v, depth, active);
            }
            Set<String> found = new HashSet<>();
            for (Expression value : values.valuesAt(v, use)) {
                found.addAll(types(value, depth + 1, active));
            }
            return found;
        }

        private Set<String> parameterTypes(IVariableBinding parameter, int depth, Set<ASTNode> active) {
            ASTNode declaration = values.unit().findDeclaringNode(parameter);
            if (!(declaration instanceof VariableDeclaration variable)) {
                return Set.of();
            }
            ASTNode parent = variable.getParent();
            if (parent instanceof LambdaExpression lambda) {
                return lambdaParameterType(lambda);
            }
            if (!(parent instanceof MethodDeclaration method) || !(variable instanceof SingleVariableDeclaration)) {
                return Set.of();
            }
            int index = method.parameters().indexOf(variable);
            IMethodBinding binding = method.resolveBinding();
            if (index < 0 || binding == null) {
                return Set.of();
            }
            Set<String> found = new HashSet<>();
            for (MethodInvocation call : values.callsTo(binding)) {
                if (call.arguments().size() > index) {
                    found.addAll(types((Expression) call.arguments().get(index), depth + 1, active));
                }
            }
            return found;
        }

        /** {@code type("<Type>", b -> ...)} or {@code newTypeWiring("<Type>", b -> ...)}. */
        private static Set<String> lambdaParameterType(LambdaExpression lambda) {
            if (lambda.getParent() instanceof MethodInvocation call
                    && Set.of("type", "newTypeWiring").contains(call.getName().getIdentifier())
                    && call.arguments().size() == 2
                    && call.arguments().get(1) == lambda) {
                return Ast.stringConstant((Expression) call.arguments().get(0))
                        .map(Set::of)
                        .orElse(Set.of());
            }
            return Set.of();
        }

        // The resolver a fetcher expression runs

        private Optional<Fetcher> fetcher(Expression expression, int depth, Set<ASTNode> active) {
            Expression e = Functions.unwrap(expression);
            if (depth > MAX_DEPTH || !active.add(e)) {
                return Optional.empty();
            }
            try {
                if (Functions.isFunctionLiteral(e)) {
                    return functions
                            .symbol(e, FETCHER_METHODS)
                            .map(s -> new Fetcher(s, Optional.empty(), Optional.empty()));
                }
                if (e instanceof MethodInvocation call) {
                    return callFetcher(call, depth, active);
                }
                Optional<IVariableBinding> variable = UnitValues.variable(e);
                if (variable.isPresent() && !variable.get().isParameter()) {
                    for (Expression value : values.valuesAt(variable.get(), e)) {
                        Optional<Fetcher> found = fetcher(value, depth + 1, active);
                        if (found.isPresent()) {
                            return found;
                        }
                    }
                }
                return Optional.empty();
            } finally {
                active.remove(e);
            }
        }

        private Optional<Fetcher> callFetcher(MethodInvocation call, int depth, Set<ASTNode> active) {
            IMethodBinding binding = call.resolveMethodBinding();
            Optional<String> id = binding == null ? Optional.empty() : SymbolIds.method(binding);
            if (id.isEmpty()) {
                return Optional.empty();
            }
            for (Object argument : call.arguments()) {
                Expression arg = (Expression) argument;
                if (functional(arg)) {
                    Optional<Fetcher> inner = fetcher(arg, depth + 1, active);
                    if (inner.isPresent()) {
                        return Optional.of(inner.get().wrappedBy(id.get()));
                    }
                }
            }
            // No functional argument: a factory, whose fetcher every field bound through it shares
            return Optional.of(new Fetcher(id.get(), Optional.empty(), id));
        }

        /** A function literal, or a value of a functional or {@code DataFetcher} type. */
        private static boolean functional(Expression argument) {
            if (Functions.isFunctionLiteral(argument)) {
                return true;
            }
            ITypeBinding type = argument.resolveTypeBinding();
            return type != null
                    && !type.isPrimitive()
                    && (type.getFunctionalInterfaceMethod() != null
                            || Ast.hasSupertype(type, Ast.named(Set.of("DataFetcher"))));
        }

        private static Set<String> union(Set<String> a, Set<String> b) {
            Set<String> all = new HashSet<>(a);
            all.addAll(b);
            return all;
        }

        /** The expressions a method returns, leaving out lambdas and classes declared in it. */
        private static List<Expression> returns(MethodDeclaration method) {
            List<Expression> returned = new ArrayList<>();
            method.getBody().accept(new ASTVisitor() {
                @Override
                public boolean visit(ReturnStatement node) {
                    if (node.getExpression() != null) {
                        returned.add(node.getExpression());
                    }
                    return false;
                }

                @Override
                public boolean visit(LambdaExpression node) {
                    return false;
                }

                @Override
                public boolean visit(AnonymousClassDeclaration node) {
                    return false;
                }

                @Override
                public boolean visit(TypeDeclarationStatement node) {
                    return false;
                }
            });
            return returned;
        }
    }
}
