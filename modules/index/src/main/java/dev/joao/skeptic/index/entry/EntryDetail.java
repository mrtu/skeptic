package dev.joao.skeptic.index.entry;

/**
 * The keys of {@link dev.joao.skeptic.core.code.EntryPointFact#detail()} the Java index writes, the convention the
 * graph (GRF-2), analysis (ANA-3) and workflows read. A key is absent when it does not apply. Ids are symbol ids as
 * DESIGN §9.3 writes them.
 */
public final class EntryDetail {

    /** Every kind: where the entry point is declared, {@code path:line}. The registration call for GraphQL fetchers
     * and background tasks, the method declaration otherwise. */
    public static final String AT = "at";

    /** GraphQL: the parent type, such as {@code Query} or {@code Experiment}. */
    public static final String TYPE = "type";

    /** GraphQL: the field name. */
    public static final String FIELD = "field";

    /**
     * GraphQL: the id of the factory method a fetcher was made by, such as {@code a.CommonFetchers#org(java.lang.Class)}.
     * Every field bound through one factory has its own row with the factory as symbol.
     */
    public static final String VIA = "via";

    /**
     * GraphQL: the id of the method wrapping the fetcher, such as {@code a.CommonFetchers#sync(a.Fn)}. The outermost
     * one when wrappers nest. Wrappers are not entry points themselves: a change to one affects every fetcher naming it.
     */
    public static final String WRAPPER = "wrapper";

    /** REST: the HTTP verb, {@code GET} to {@code DELETE}, or {@code ANY} for a mapping that names none. */
    public static final String VERB = "verb";

    /** REST: the path, class prefix and method mapping joined, such as {@code /api/experiments/{id}}. */
    public static final String PATH = "path";

    /** Filters, error handlers, migrations and REST: the id of the declaring class. */
    public static final String CLASS = "class";

    /** Error handlers: the ids of the exceptions handled, comma separated. */
    public static final String EXCEPTION = "exception";

    /**
     * Background: what runs the task, {@code ScheduledExecutorService#scheduleAtFixedRate}, {@code new Thread} or
     * {@code @Scheduled}.
     */
    public static final String SCHEDULER = "scheduler";

    /** Lifecycle: {@code startup} or {@code shutdown}. */
    public static final String PHASE = "phase";

    private EntryDetail() {}
}
