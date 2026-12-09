package dev.joao.skeptic.app.api.code;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.PathResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Why a ready index may find no callers, or no path to an entry point, although the code runs (DESIGN §9.4). "No
 * callers found" is never presented as dead code. The same reasons the MCP navigation tools give the agent.
 */
final class EmptyReasons {

    /** Packages named in the unresolved types reason. */
    static final int NAMED_PACKAGES = 3;

    private EmptyReasons() {}

    static List<String> of(Optional<IndexStatus> status) {
        List<String> reasons = new ArrayList<>(List.of(
                "Not proof of dead code: the index sees only calls written in Java source at this commit.",
                "Reflection: code called by name at run time (Class.forName, Method.invoke, Jackson, JDBI) has no"
                        + " call edge.",
                "Spring or framework wiring: beans, @Bean methods, listeners, GraphQL and servlet wiring call it"
                        + " without a call in the source.",
                "Unresolved types: a call whose receiver type did not resolve is matched by name only, or lost."
                        + status.map(EmptyReasons::unresolved).orElse(""),
                "Callers outside the indexed Java sources: generated code, other languages and other repositories."));
        status.map(IndexStatus::skippedUnits).flatMap(EmptyReasons::skipped).ifPresent(reasons::add);
        return List.copyOf(reasons);
    }

    /**
     * What the entry points searched leave out, when the index recorded no kind but {@code MAIN}, as until IDX-2
     * (APP4-2): GraphQL, REST and the other server entry points are missing, and tests come from annotations. Empty
     * when it recorded other kinds.
     */
    static List<String> coverage(PathResult found) {
        if (!found.onlyMainRecorded()) {
            return List.of();
        }
        List<String> notes = new ArrayList<>();
        notes.add("Entry points: the index at this commit records only main methods, so GraphQL resolvers, REST"
                + " handlers, servlet filters, migrations and background jobs are not entry points yet, and no path"
                + " to them is found.");
        if (found.testsFromAnnotations()) {
            notes.add("Tests: methods annotated @Test (or another JUnit test annotation) count as test entry points,"
                    + " as the agent's tests_for counts them. A test reached only through reflection or Spring wiring"
                    + " is not found.");
        }
        return List.copyOf(notes);
    }

    /** The reason for files the index skipped, when it skipped any. */
    static Optional<String> skipped(int count) {
        if (count <= 0) {
            return Optional.empty();
        }
        return Optional.of("Skipped files: " + count + (count == 1 ? " source file" : " source files")
                + " at this commit could not be indexed, so calls made from them are missing although the index is"
                + " ready.");
    }

    /** The commit's resolution rate and the packages with the most unresolved call sites. */
    static String unresolved(IndexStatus status) {
        StringBuilder out = new StringBuilder(String.format(
                Locale.ROOT, " %.1f%% of call sites resolved at this commit", status.resolutionRate() * 100));
        List<Map.Entry<String, Integer>> top = status.unresolvedTypes().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue()
                        .reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(NAMED_PACKAGES)
                .toList();
        for (int i = 0; i < top.size(); i++) {
            out.append(i == 0 ? ", most unresolved under " : ", ")
                    .append(top.get(i).getKey())
                    .append(" (")
                    .append(top.get(i).getValue())
                    .append(')');
        }
        return out.append('.').toString();
    }
}
