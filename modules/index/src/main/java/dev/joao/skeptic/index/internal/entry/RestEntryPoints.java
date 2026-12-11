package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 * REST endpoints (DESIGN §9.5): methods of a {@code @RestController} class with a mapping annotation. The path is
 * the class's {@code @RequestMapping} prefix joined to the method's mapping, one row per path and verb.
 * {@code @GetMapping} to {@code @PatchMapping} give their verb, {@code @RequestMapping} the verbs of its
 * {@code method} member, or {@code ANY} without one. Displayed as {@code POST /api/experiments}.
 */
final class RestEntryPoints implements UnitVisitor {

    private static final Map<String, String> VERBS = Map.of(
            "GetMapping", "GET",
            "PostMapping", "POST",
            "PutMapping", "PUT",
            "DeleteMapping", "DELETE",
            "PatchMapping", "PATCH");

    static final String ANY = "ANY";

    @Override
    public void visit(UnitContext context) {
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(TypeDeclaration node) {
                if (Ast.annotated(node.modifiers(), Set.of("RestController"))) {
                    controller(context, node);
                }
                return true;
            }
        });
    }

    private static void controller(UnitContext context, TypeDeclaration type) {
        ITypeBinding binding = type.resolveBinding();
        Optional<String> classId = binding == null ? Optional.empty() : SymbolIds.type(binding);
        if (classId.isEmpty()) {
            return;
        }
        List<String> prefixes = Ast.annotation(type.modifiers(), "RequestMapping"::equals)
                .map(RestEntryPoints::paths)
                .orElse(List.of(""));
        for (MethodDeclaration method : type.getMethods()) {
            IMethodBinding methodBinding = method.resolveBinding();
            Optional<String> id = methodBinding == null ? Optional.empty() : SymbolIds.method(methodBinding);
            if (id.isEmpty()) {
                continue;
            }
            for (Annotation mapping : Ast.annotations(method.modifiers())) {
                List<String> verbs = verbs(mapping);
                if (verbs.isEmpty()) {
                    continue;
                }
                for (String prefix : prefixes) {
                    for (String path : paths(mapping)) {
                        String joined = join(prefix, path);
                        for (String verb : verbs) {
                            context.sink()
                                    .entryPoint(new EntryPointFact(
                                            SymbolId.of(id.get()),
                                            EntryPointKind.REST,
                                            verb + " " + joined,
                                            false,
                                            Map.of(
                                                    EntryDetail.VERB,
                                                    verb,
                                                    EntryDetail.PATH,
                                                    joined,
                                                    EntryDetail.CLASS,
                                                    classId.get(),
                                                    EntryDetail.AT,
                                                    Ast.at(context, method))));
                        }
                    }
                }
            }
        }
    }

    /** The verbs a mapping annotation maps, empty for an annotation that is not a mapping. */
    static List<String> verbs(Annotation annotation) {
        String name = Ast.simpleName(annotation);
        String fixed = VERBS.get(name);
        if (fixed != null) {
            return List.of(fixed);
        }
        if (!name.equals("RequestMapping")) {
            return List.of();
        }
        Set<String> verbs = new LinkedHashSet<>();
        for (Expression method : Ast.values(annotation, "method")) {
            Ast.enumConstant(method).ifPresent(v -> verbs.add(v.toUpperCase(Locale.ROOT)));
        }
        return verbs.isEmpty() ? List.of(ANY) : List.copyOf(verbs);
    }

    /** The paths of a mapping, {@code value} and {@code path}, or one empty path without either. */
    static List<String> paths(Annotation annotation) {
        List<String> paths = new ArrayList<>();
        for (String member : List.of("value", "path")) {
            for (Expression value : Ast.values(annotation, member)) {
                Ast.stringConstant(value).ifPresent(paths::add);
            }
        }
        return paths.isEmpty() ? List.of("") : paths;
    }

    /** A prefix and a path joined with one slash, with a leading slash and no trailing one. */
    static String join(String prefix, String path) {
        String joined = ("/" + prefix + "/" + path).replaceAll("/+", "/");
        return joined.length() > 1 && joined.endsWith("/") ? joined.substring(0, joined.length() - 1) : joined;
    }
}
