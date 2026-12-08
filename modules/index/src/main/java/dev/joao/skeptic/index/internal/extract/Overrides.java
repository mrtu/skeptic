package dev.joao.skeptic.index.internal.extract;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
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
}
