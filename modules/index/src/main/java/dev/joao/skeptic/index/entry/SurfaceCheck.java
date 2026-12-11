package dev.joao.skeptic.index.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The overlay cross-check of DESIGN §9.5 without a dependency on the overlay: the caller (WF-5) turns the overlay's
 * {@code route} and {@code gql-field} surfaces into {@link Surface}s and passes the commit's entry points. Pure, so it
 * reads nothing.
 *
 * <p>Matching:
 *
 * <ul>
 *   <li>A {@link Route} matches a {@link EntryPointKind#REST} entry point with the same path and verb. Paths compare
 *       with one leading slash, no trailing or doubled slash, and path variables unnamed, so {@code /a/{id}/} and
 *       {@code a/{experimentId}} are the same. Verbs ignore case, and {@code ANY} or {@code *} on either side
 *       matches every verb.
 *   <li>A {@link GqlField} matches a GraphQL entry point of any of the three kinds with the same {@code type} and
 *       {@code field} detail.
 * </ul>
 *
 * <p>A surface without a matching entry point is a {@link Problem#NO_ENTRY_POINT}. An entry point without a surface
 * is a {@link Problem#NO_SURFACE} only where the surfaces claim to cover it: REST entry points when there is at least
 * one route, GraphQL entry points when at least one {@code gql-field} surface has the same type. So an overlay that
 * documents only root fields doesn't flag every type field.
 */
public final class SurfaceCheck {

    private SurfaceCheck() {}

    /** An overlay surface, with where the overlay declares it. */
    public sealed interface Surface permits Route, GqlField {
        RepoPath file();

        int line();
    }

    /** A {@code route} surface: an HTTP verb and path. */
    public record Route(String verb, String path, RepoPath file, int line) implements Surface {}

    /** A {@code gql-field} surface: a GraphQL type and field. */
    public record GqlField(String type, String field, RepoPath file, int line) implements Surface {}

    public enum Problem {
        /** A surface the index has no entry point for. */
        NO_ENTRY_POINT,
        /** An entry point the surfaces miss. */
        NO_SURFACE
    }

    /**
     * One mismatch.
     *
     * @param key {@code VERB /path} or {@code Type.field}, as compared
     * @param at the surface's {@code file:line}, or the entry point's {@link EntryDetail#AT}, empty when it has none
     */
    public record Mismatch(
            Problem problem, String key, Optional<Surface> surface, Optional<EntryPointFact> entryPoint, String at) {}

    /** The mismatches, the surfaces' in their order first, then the entry points' in theirs. */
    public static List<Mismatch> check(List<? extends Surface> surfaces, List<EntryPointFact> entryPoints) {
        List<Mismatch> mismatches = new ArrayList<>();
        boolean anyRoute = false;
        Set<String> coveredTypes = new HashSet<>();
        for (Surface surface : surfaces) {
            switch (surface) {
                case Route _ -> anyRoute = true;
                case GqlField field -> coveredTypes.add(field.type());
            }
            if (entryPoints.stream().noneMatch(e -> matches(surface, e))) {
                mismatches.add(new Mismatch(
                        Problem.NO_ENTRY_POINT,
                        key(surface),
                        Optional.of(surface),
                        Optional.empty(),
                        surface.file().value() + ":" + surface.line()));
            }
        }
        for (EntryPointFact entry : entryPoints) {
            boolean covered = entry.kind() == EntryPointKind.REST
                    ? anyRoute
                    : isGraphQl(entry.kind()) && coveredTypes.contains(detail(entry, EntryDetail.TYPE));
            if (covered && surfaces.stream().noneMatch(s -> matches(s, entry))) {
                mismatches.add(new Mismatch(
                        Problem.NO_SURFACE,
                        key(entry),
                        Optional.empty(),
                        Optional.of(entry),
                        detail(entry, EntryDetail.AT)));
            }
        }
        return List.copyOf(mismatches);
    }

    static boolean matches(Surface surface, EntryPointFact entry) {
        return switch (surface) {
            case Route route ->
                entry.kind() == EntryPointKind.REST
                        && normalisePath(route.path()).equals(normalisePath(detail(entry, EntryDetail.PATH)))
                        && verbsMatch(route.verb(), detail(entry, EntryDetail.VERB));
            case GqlField field ->
                isGraphQl(entry.kind())
                        && field.type().equals(detail(entry, EntryDetail.TYPE))
                        && field.field().equals(detail(entry, EntryDetail.FIELD));
        };
    }

    /** One leading slash, no doubled or trailing slash, path variables unnamed. */
    static String normalisePath(String path) {
        String unnamed = path.strip().replaceAll("\\{[^}]*}", "{}");
        String collapsed = ("/" + unnamed).replaceAll("/+", "/");
        return collapsed.length() > 1 && collapsed.endsWith("/")
                ? collapsed.substring(0, collapsed.length() - 1)
                : collapsed;
    }

    private static boolean verbsMatch(String a, String b) {
        String left = a.strip().toUpperCase(Locale.ROOT);
        String right = b.strip().toUpperCase(Locale.ROOT);
        return left.equals(right) || isAny(left) || isAny(right);
    }

    private static boolean isAny(String verb) {
        return verb.equals("ANY") || verb.equals("*");
    }

    private static boolean isGraphQl(EntryPointKind kind) {
        return kind == EntryPointKind.GRAPHQL_QUERY
                || kind == EntryPointKind.GRAPHQL_MUTATION
                || kind == EntryPointKind.GRAPHQL_FIELD;
    }

    private static String key(Surface surface) {
        return switch (surface) {
            case Route route -> route.verb().strip().toUpperCase(Locale.ROOT) + " " + normalisePath(route.path());
            case GqlField field -> field.type() + "." + field.field();
        };
    }

    private static String key(EntryPointFact entry) {
        return entry.kind() == EntryPointKind.REST
                ? detail(entry, EntryDetail.VERB) + " " + normalisePath(detail(entry, EntryDetail.PATH))
                : detail(entry, EntryDetail.TYPE) + "." + detail(entry, EntryDetail.FIELD);
    }

    private static String detail(EntryPointFact entry, String key) {
        return entry.detail().getOrDefault(key, "");
    }
}
