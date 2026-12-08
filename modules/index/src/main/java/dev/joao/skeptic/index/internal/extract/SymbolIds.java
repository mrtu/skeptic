package dev.joao.skeptic.index.internal.extract;

import java.util.Optional;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;

/**
 * Symbol ids from JDT bindings (DESIGN §9.3). Types are their binary name, so nested, local and anonymous types use
 * {@code $} ({@code a.Outer$Inner}, {@code a.Outer$1}). Methods are {@code type#name(erasures)} with each parameter
 * erased and written the same way, arrays as {@code []}. Constructors use the simple type name, as in
 * {@code a.Hello#Hello()}. Fields are {@code type#name}. Lambda ids are added by the extractor, since they depend
 * on source order.
 *
 * <p>Generic declarations are named by their declaration, never by a parameterised use, so a call to
 * {@code Generic<String>.set(s)} and the declaration of {@code set(T)} share the id {@code Generic#set(java.lang.Object)}.
 */
public final class SymbolIds {

    /** The prefix of an unresolved call's target: {@code ?#name(argCount)}. */
    public static final String UNRESOLVED_PREFIX = "?#";

    private SymbolIds() {}

    /** The id of a type, absent when JDT could not name it. */
    public static Optional<String> type(ITypeBinding binding) {
        ITypeBinding erased = binding.getErasure();
        if (erased.isTypeVariable() || erased.isCapture() || erased.isWildcardType()) {
            return Optional.empty();
        }
        if (erased.isArray()) {
            return type(erased.getElementType());
        }
        if (erased.isPrimitive()) {
            return Optional.of(erased.getName());
        }
        String binary = erased.getBinaryName();
        if (binary != null && !binary.isEmpty()) {
            return Optional.of(binary);
        }
        String qualified = erased.getQualifiedName();
        return qualified.isEmpty() ? Optional.empty() : Optional.of(qualified);
    }

    /** The id of a method or constructor, absent when its declaring type has no name. */
    public static Optional<String> method(IMethodBinding binding) {
        IMethodBinding declaration = binding.getMethodDeclaration();
        ITypeBinding owner = declaration.getDeclaringClass();
        if (owner == null) {
            return Optional.empty();
        }
        return type(owner).map(typeId -> {
            String name = declaration.isConstructor() ? simpleTypeName(typeId) : declaration.getName();
            StringBuilder id =
                    new StringBuilder(typeId).append('#').append(name).append('(');
            ITypeBinding[] parameters = declaration.getParameterTypes();
            for (int i = 0; i < parameters.length; i++) {
                if (i > 0) {
                    id.append(',');
                }
                id.append(erasure(parameters[i]));
            }
            return id.append(')').toString();
        });
    }

    /** The id of a field or enum constant. Absent for locals and parameters. */
    public static Optional<String> field(IVariableBinding binding) {
        if (!binding.isField()) {
            return Optional.empty();
        }
        IVariableBinding declaration = binding.getVariableDeclaration();
        ITypeBinding owner = declaration.getDeclaringClass();
        if (owner == null) {
            return Optional.empty();
        }
        return type(owner).map(typeId -> typeId + "#" + declaration.getName());
    }

    /** The target id of a call that did not resolve: the name and the argument count. */
    public static String unresolved(String name, int arguments) {
        return UNRESOLVED_PREFIX + name + "(" + arguments + ")";
    }

    /** The simple name of a type id: after the last {@code .} or {@code $}. */
    public static String simpleTypeName(String typeId) {
        return typeId.substring(Math.max(typeId.lastIndexOf('.'), typeId.lastIndexOf('$')) + 1);
    }

    /** A parameter type as it appears in a method id. */
    static String erasure(ITypeBinding parameter) {
        ITypeBinding erased = parameter.getErasure();
        if (erased.isArray()) {
            return erasure(erased.getElementType()) + "[]".repeat(erased.getDimensions());
        }
        if (erased.isPrimitive()) {
            return erased.getName();
        }
        return type(erased).orElseGet(erased::getName);
    }
}
