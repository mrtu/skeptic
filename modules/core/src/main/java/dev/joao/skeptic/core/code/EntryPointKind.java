package dev.joao.skeptic.core.code;

/** Entry point kinds (DESIGN §9.5). */
public enum EntryPointKind {
    GRAPHQL_QUERY,
    GRAPHQL_MUTATION,
    GRAPHQL_FIELD,
    REST,
    SERVLET_FILTER,
    ERROR_HANDLER,
    MIGRATION,
    BACKGROUND,
    LIFECYCLE,
    MAIN,
    TEST
}
