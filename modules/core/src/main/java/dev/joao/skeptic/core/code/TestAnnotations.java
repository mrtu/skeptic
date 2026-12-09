package dev.joao.skeptic.core.code;

import java.util.Set;

/**
 * What makes a method a test when the index records no {@link EntryPointKind#TEST} entry points, as it does until
 * IDX-2 extracts them: a JUnit test annotation on its declaration. The REST API's entry paths and the MCP
 * {@code tests_for} and {@code paths_to_entry_points} tools all count tests this way.
 */
public final class TestAnnotations {
    /** Simple names of the annotations that make a method a test. */
    public static final Set<String> NAMES =
            Set.of("Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate");

    private TestAnnotations() {}

    /** True for a test annotation as written or resolved, such as {@code Test} or {@code org.junit.Test}. */
    public static boolean isTestAnnotation(String annotation) {
        return NAMES.contains(annotation.substring(annotation.lastIndexOf('.') + 1));
    }

    /** True for a method whose declaration carries a test annotation. A lambda or a type is never a test. */
    public static boolean isTestMethod(SymbolFact symbol) {
        return symbol.kind() == SymbolKind.METHOD
                && symbol.annotations().stream().anyMatch(TestAnnotations::isTestAnnotation);
    }
}
