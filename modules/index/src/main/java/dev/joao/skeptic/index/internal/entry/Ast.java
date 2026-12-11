package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.ArrayInitializer;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldAccess;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MemberValuePair;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NormalAnnotation;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SingleMemberAnnotation;
import org.eclipse.jdt.core.dom.TypeLiteral;

/** AST and binding helpers shared by the entry point visitors. Annotations are matched by simple name. */
final class Ast {

    private Ast() {}

    static String lastSegment(Name name) {
        return switch (name) {
            case SimpleName simple -> simple.getIdentifier();
            case QualifiedName qualified -> qualified.getName().getIdentifier();
            default -> name.getFullyQualifiedName();
        };
    }

    /** The annotations among a declaration's modifiers. */
    static List<Annotation> annotations(List<?> modifiers) {
        List<Annotation> annotations = new ArrayList<>();
        for (Object modifier : modifiers) {
            if (modifier instanceof Annotation annotation) {
                annotations.add(annotation);
            }
        }
        return annotations;
    }

    /** The first annotation whose simple name passes {@code name}. */
    static Optional<Annotation> annotation(List<?> modifiers, Predicate<String> name) {
        return annotations(modifiers).stream()
                .filter(a -> name.test(lastSegment(a.getTypeName())))
                .findFirst();
    }

    static boolean annotated(List<?> modifiers, Set<String> names) {
        return annotation(modifiers, names::contains).isPresent();
    }

    static String simpleName(Annotation annotation) {
        return lastSegment(annotation.getTypeName());
    }

    /** The values of an annotation member, an array flattened. {@code value} includes a single-member annotation's. */
    static List<Expression> values(Annotation annotation, String member) {
        List<Expression> values = new ArrayList<>();
        switch (annotation) {
            case SingleMemberAnnotation single when member.equals("value") -> flatten(single.getValue(), values);
            case NormalAnnotation normal -> {
                for (Object item : normal.values()) {
                    MemberValuePair pair = (MemberValuePair) item;
                    if (pair.getName().getIdentifier().equals(member)) {
                        flatten(pair.getValue(), values);
                    }
                }
            }
            default -> {}
        }
        return values;
    }

    private static void flatten(Expression value, List<Expression> into) {
        if (value instanceof ArrayInitializer array) {
            for (Object element : array.expressions()) {
                into.add((Expression) element);
            }
        } else {
            into.add(value);
        }
    }

    /** A string literal, a concatenation of them or a constant. */
    static Optional<String> stringConstant(Expression expression) {
        return expression.resolveConstantExpressionValue() instanceof String value
                ? Optional.of(value)
                : Optional.empty();
    }

    /** {@code RequestMethod.POST} or a statically imported {@code POST}, as {@code POST}. */
    static Optional<String> enumConstant(Expression expression) {
        return switch (expression) {
            case Name name -> Optional.of(lastSegment(name));
            case FieldAccess access -> Optional.of(access.getName().getIdentifier());
            default -> Optional.empty();
        };
    }

    /** The id of the type in {@code X.class}. */
    static Optional<String> classLiteral(Expression expression) {
        if (expression instanceof TypeLiteral literal) {
            ITypeBinding binding = literal.getType().resolveBinding();
            return binding == null ? Optional.empty() : SymbolIds.type(binding);
        }
        return Optional.empty();
    }

    /** True when {@code type} or one of its supertypes, transitively, passes {@code test}. Erasures compared. */
    static boolean hasSupertype(ITypeBinding type, Predicate<ITypeBinding> test) {
        Deque<ITypeBinding> todo = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        todo.push(type.getErasure());
        while (!todo.isEmpty()) {
            ITypeBinding next = todo.pop().getErasure();
            if (!seen.add(next.getKey())) {
                continue;
            }
            if (test.test(next)) {
                return true;
            }
            ITypeBinding superclass = next.getSuperclass();
            if (superclass != null) {
                todo.push(superclass);
            }
            for (ITypeBinding implemented : next.getInterfaces()) {
                todo.push(implemented);
            }
        }
        return false;
    }

    /** A type whose simple name is one of {@code names}. */
    static Predicate<ITypeBinding> named(Set<String> names) {
        return t -> names.contains(t.getErasure().getName());
    }

    /** The nearest concrete method named {@code name} with {@code parameters} parameters, up the superclasses. */
    static Optional<IMethodBinding> concreteMethod(ITypeBinding type, String name, int parameters) {
        for (ITypeBinding t = type; t != null; t = t.getSuperclass()) {
            for (IMethodBinding method : t.getDeclaredMethods()) {
                if (method.getName().equals(name)
                        && method.getParameterTypes().length == parameters
                        && !Modifier.isAbstract(method.getModifiers())) {
                    return Optional.of(method);
                }
            }
        }
        return Optional.empty();
    }

    static boolean isConcreteClass(ITypeBinding binding) {
        return binding.isClass() && !Modifier.isAbstract(binding.getModifiers());
    }

    /** {@code path:line} of a node. */
    static String at(UnitContext context, ASTNode node) {
        return context.path().value() + ":" + context.line(node.getStartPosition());
    }

    /** {@code path:line} of a method's name. */
    static String at(UnitContext context, MethodDeclaration method) {
        return at(context, method.getName());
    }

    /** {@code Type#name} for a method id, {@code CommonFetchers#org} for {@code a.CommonFetchers#org(java.lang.Class)}. */
    static String shortMethod(String id) {
        int hash = id.indexOf('#');
        if (hash < 0) {
            return SymbolIds.simpleTypeName(id);
        }
        int paren = id.indexOf('(', hash);
        return SymbolIds.simpleTypeName(id.substring(0, hash)) + "#"
                + id.substring(hash + 1, paren < 0 ? id.length() : paren);
    }

    /** {@code Type#method} of the method enclosing a node, or the type's simple name outside methods. */
    static String enclosingLabel(ASTNode node) {
        for (ASTNode n = node; n != null; n = n.getParent()) {
            if (n instanceof MethodDeclaration method) {
                IMethodBinding binding = method.resolveBinding();
                if (binding != null) {
                    return SymbolIds.method(binding)
                            .map(Ast::shortMethod)
                            .orElse(method.getName().getIdentifier());
                }
                return method.getName().getIdentifier();
            }
            if (n instanceof AbstractTypeDeclaration type) {
                return type.getName().getIdentifier();
            }
        }
        return "?";
    }
}
