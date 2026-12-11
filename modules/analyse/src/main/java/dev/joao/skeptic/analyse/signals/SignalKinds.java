package dev.joao.skeptic.analyse.signals;

import java.util.List;

/** The kebab-case kinds of the signals of DESIGN §6.5, one per detector. */
public final class SignalKinds {
    /** A GraphQL, REST, filter, background or other entry point at the head that the merge-base does not have. */
    public static final String NEW_ENTRY_POINT = "new-entry-point";
    /** A field of a GraphQL schema file at the merge-base that no changed schema file declares at the head. */
    public static final String GRAPHQL_FIELD_REMOVED = "graphql-field-removed";
    /** A GraphQL field whose type or argument types differ between the merge-base and the head. */
    public static final String GRAPHQL_FIELD_RETYPED = "graphql-field-retyped";
    /** An added {@code catch} of {@code Exception} or {@code Throwable}. */
    public static final String BROAD_CATCH = "broad-catch";
    /** A changed {@code catch} block with no code in it. */
    public static final String EMPTY_CATCH = "empty-catch";
    /** A call to a DAO or query API inside a loop of a changed method (heuristic). */
    public static final String QUERY_IN_LOOP = "query-in-loop";
    /** A call to an HTTP client inside a loop of a changed method (heuristic). */
    public static final String HTTP_IN_LOOP = "http-in-loop";
    /** A changed method calling an HTTP client with no timeout set in the same method. */
    public static final String OUTBOUND_CALL_WITHOUT_TIMEOUT = "outbound-call-without-timeout";
    /** An added call to a DAO method that takes no org or app id. */
    public static final String DAO_WITHOUT_TENANT_SCOPE = "dao-without-tenant-scope";
    /** A configuration key at the head that the merge-base's file does not have. */
    public static final String NEW_CONFIG_KEY = "new-config-key";
    /** A third-party artefact, Bazel label or package the head depends on and the merge-base does not. */
    public static final String NEW_DEPENDENCY = "new-dependency";
    /** A changed method or constructor that no test entry point reaches. */
    public static final String UNTESTED_CHANGE = "untested-change";
    /** A test removed by a PR that also changes or removes the code it called. */
    public static final String TEST_DELETED_WITH_CODE = "test-deleted-with-code";
    /** An added {@code @Disabled} or {@code @Ignore}. */
    public static final String TEST_DISABLED = "test-disabled";
    /** A Flyway versioned migration that exists at the merge-base, edited, renamed or deleted. */
    public static final String APPLIED_MIGRATION_EDITED = "applied-migration-edited";
    /** A changed method or constructor with more callers than a threshold. */
    public static final String HIGH_FAN_IN = "high-fan-in";
    /** An added {@code TODO} comment that names no ticket. */
    public static final String TODO_WITHOUT_TICKET = "todo-without-ticket";

    /** Every kind, in DESIGN §6.5's order. */
    public static final List<String> ALL = List.of(
            NEW_ENTRY_POINT,
            GRAPHQL_FIELD_REMOVED,
            GRAPHQL_FIELD_RETYPED,
            BROAD_CATCH,
            EMPTY_CATCH,
            QUERY_IN_LOOP,
            HTTP_IN_LOOP,
            OUTBOUND_CALL_WITHOUT_TIMEOUT,
            DAO_WITHOUT_TENANT_SCOPE,
            NEW_CONFIG_KEY,
            NEW_DEPENDENCY,
            UNTESTED_CHANGE,
            TEST_DELETED_WITH_CODE,
            TEST_DISABLED,
            APPLIED_MIGRATION_EDITED,
            HIGH_FAN_IN,
            TODO_WITHOUT_TICKET);

    private SignalKinds() {}
}
