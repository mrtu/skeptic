package dev.joao.skeptic.index.entry;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;

/**
 * The GraphQL schema check of one index run (DESIGN §9.5): each root field of the {@code .graphqls} files (the
 * {@code Query} and {@code Mutation} types, or those a {@code schema {}} block names, extensions included) against
 * the fetchers the index recorded under the same type.
 *
 * @param schemaFiles the schema files parsed
 * @param fields every root field and every root fetcher, in schema order then registration order
 */
public record EntryPointCheck(int schemaFiles, List<CheckedField> fields) {
    public EntryPointCheck {
        fields = List.copyOf(fields);
    }

    /** How a field came out of the check. */
    public enum Status {
        /** A schema field with a recorded resolver. The location is the schema field's. */
        MATCHED,
        /** A schema field no fetcher is registered for. The location is the schema field's. */
        NO_RESOLVER,
        /** A fetcher registered for a root field the schema doesn't have. The location is the registration's. */
        NO_SCHEMA_FIELD
    }

    /**
     * One field.
     *
     * @param resolver the recorded resolver, absent for {@link Status#NO_RESOLVER}
     */
    public record CheckedField(
            Status status, String type, String field, RepoPath path, int line, Optional<SymbolId> resolver) {

        /** {@code path:line}. */
        public String at() {
            return path.value() + ":" + line;
        }
    }

    /** The counts, as {@code IndexReport} carries them. */
    public record Summary(int schemaFiles, int matched, int withoutResolver, int withoutSchemaField) {

        /** Matched schema fields over all schema fields, 1 when the schema has none. */
        public double matchRate() {
            int all = matched + withoutResolver;
            return all == 0 ? 1.0 : (double) matched / all;
        }
    }

    public List<CheckedField> matched() {
        return of(Status.MATCHED);
    }

    public List<CheckedField> withoutResolver() {
        return of(Status.NO_RESOLVER);
    }

    public List<CheckedField> withoutSchemaField() {
        return of(Status.NO_SCHEMA_FIELD);
    }

    public Summary summary() {
        return new Summary(
                schemaFiles,
                matched().size(),
                withoutResolver().size(),
                withoutSchemaField().size());
    }

    private List<CheckedField> of(Status status) {
        return fields.stream().filter(f -> f.status() == status).toList();
    }
}
