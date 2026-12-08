package dev.joao.skeptic.index.internal.extract;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.Modifier;

/**
 * Direct overrides: for each supertype branch, the nearest method the given one overrides. If {@code C extends B
 * extends A} and both {@code B} and {@code A} declare {@code m}, {@code C#m} overrides only {@code B#m}. If
 * {@code B} doesn't declare it, {@code C#m} overrides {@code A#m}. Library supertypes count, so {@code toString}
 * overrides {@code java.lang.Object#toString()}.
 */
final class Overrides {

    private Overrides() {}

    static Set<String> directlyOverridden(IMethodBinding method) {
        Set<String> result = new LinkedHashSet<>();
        int modifiers = method.getModifiers();
        ITypeBinding owner = method.getDeclaringClass();
        if (method.isConstructor() || Modifier.isStatic(modifiers) || Modifier.isPrivate(modifiers) || owner == null) {
            return result;
        }
        search(method, owner, result, new HashSet<>());
        return result;
    }

    private static void search(IMethodBinding method, ITypeBinding type, Set<String> result, Set<String> seen) {
        for (ITypeBinding supertype : supertypes(type)) {
            if (!seen.add(supertype.getErasure().getKey())) {
                continue;
            }
            boolean found = false;
            for (IMethodBinding candidate : supertype.getDeclaredMethods()) {
                if (!candidate.isConstructor() && method.overrides(candidate)) {
                    SymbolIds.method(candidate).ifPresent(result::add);
                    found = true;
                }
            }
            if (!found) {
                search(method, supertype, result, seen);
            }
        }
    }

    private static List<ITypeBinding> supertypes(ITypeBinding type) {
        List<ITypeBinding> supertypes = new ArrayList<>();
        ITypeBinding superclass = type.getSuperclass();
        if (superclass != null && !superclass.isRecovered()) {
            supertypes.add(superclass);
        }
        for (ITypeBinding iface : type.getInterfaces()) {
            if (!iface.isRecovered()) {
                supertypes.add(iface);
            }
        }
        return supertypes;
    }

    /** {@code implementation} implements {@code overridden} for a subtype that inherits it. Both are ids. */
    record Inherited(String implementation, String overridden) {}

    /**
     * Overrides by inheritance: for {@code class C extends B implements I}, where {@code B} declares {@code m()}
     * without implementing {@code I}, {@code B#m()} implements {@code I#m()} for {@code C}. Without this edge a
     * call through {@code I} never reaches {@code B#m()}. Only the nearest interface declaration of each method
     * counts, only interfaces the superclass doesn't already implement are searched (the superclass's own
     * declaration records those), and a method {@code type} declares itself is left to its own override search.
     */
    static List<Inherited> inheritedImplementations(ITypeBinding type) {
        ITypeBinding superclass = type.getSuperclass();
        if (type.isInterface() || superclass == null || superclass.isRecovered()) {
            return List.of();
        }
        List<IMethodBinding> wanted = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ITypeBinding iface : type.getInterfaces()) {
            collectInterfaceMethods(iface, superclass, wanted, seen);
        }
        List<Inherited> result = new ArrayList<>();
        for (IMethodBinding method : wanted) {
            if (isShadowed(method, wanted) || declaresOverride(type, method)) {
                continue;
            }
            inheritedImplementation(superclass, method)
                    .flatMap(SymbolIds::method)
                    .ifPresent(from -> SymbolIds.method(method).ifPresent(to -> result.add(new Inherited(from, to))));
        }
        return result;
    }

    private static void collectInterfaceMethods(
            ITypeBinding iface, ITypeBinding superclass, List<IMethodBinding> methods, Set<String> seen) {
        if (iface.isRecovered()
                || !seen.add(iface.getErasure().getKey())
                || superclass.getErasure().isSubTypeCompatible(iface.getErasure())) {
            return;
        }
        for (IMethodBinding method : iface.getDeclaredMethods()) {
            int modifiers = method.getModifiers();
            if (!method.isConstructor() && !Modifier.isStatic(modifiers) && !Modifier.isPrivate(modifiers)) {
                methods.add(method);
            }
        }
        for (ITypeBinding parent : iface.getInterfaces()) {
            collectInterfaceMethods(parent, superclass, methods, seen);
        }
    }

    /** True when a nearer interface method in {@code all} overrides {@code method}. */
    private static boolean isShadowed(IMethodBinding method, List<IMethodBinding> all) {
        for (IMethodBinding other : all) {
            if (!other.isEqualTo(method) && other.overrides(method)) {
                return true;
            }
        }
        return false;
    }

    private static boolean declaresOverride(ITypeBinding type, IMethodBinding method) {
        for (IMethodBinding declared : type.getDeclaredMethods()) {
            if (!declared.isConstructor() && declared.overrides(method)) {
                return true;
            }
        }
        return false;
    }

    /** The nearest superclass method that implements {@code method}, when it is declared in source. */
    private static Optional<IMethodBinding> inheritedImplementation(ITypeBinding superclass, IMethodBinding method) {
        Set<String> seen = new HashSet<>();
        for (ITypeBinding type = superclass;
                type != null
                        && !type.isRecovered()
                        && seen.add(type.getErasure().getKey());
                type = type.getSuperclass()) {
            for (IMethodBinding candidate : type.getDeclaredMethods()) {
                int modifiers = candidate.getModifiers();
                if (!candidate.isConstructor()
                        && !Modifier.isStatic(modifiers)
                        && !Modifier.isPrivate(modifiers)
                        && candidate.getName().equals(method.getName())
                        && candidate.isSubsignature(method)) {
                    return type.getErasure().isFromSource() ? Optional.of(candidate) : Optional.empty();
                }
            }
        }
        return Optional.empty();
    }
}
